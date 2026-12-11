package model

import chisel3._
import chiseltest._
import config.NumericalPrecision
import control.StorageLayout
import generator.{BankedModelExecutor, SchedulingPlan}
import java.nio.file.Paths
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils.{clampSigned, divideRoundEven, receiveTensor, sendTensor}

class BankedResidualSpec extends AnyFlatSpec with ChiselScalatestTester {
  private val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
  private def fixture(nodes: Seq[ModelNode], in: Seq[Int], out: Seq[Int],
                      parameters: Map[String, ParameterData] = Map.empty): QuantizedModel =
    new QuantizedModel("banked_residual", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", 1 +: in, "int8", None)),
      Seq(ModelPort("output", 1 +: out, "int8", Some(nodes.last.outputTensor))), nodes,
      Map("input" -> QuantizationParams(1.0, 0, "int8")), parameters)

  private def check(model: QuantizedModel, p: Int, input: Seq[BigInt], expected: Seq[BigInt],
                    chain: Boolean = true, dual: Boolean = false,
                    pipelining: Boolean = config.MemoryPipelining.enabled): Unit = {
    val plan = SchedulingPlan.build(model, chainOperators = chain)
    class DrainProbe extends BankedModelExecutor(model, p, NumericalPrecision.Default, chainOperators = chain,
      dualPortActivation = dual, pipelining = pipelining) {
      val drained = IO(Output(Bool()))
      val readBusy = IO(Output(Bool()))
      drained := selectedDrained
      readBusy := fabric.io.readBusy || skip.get.io.readBusy
    }
    test(new DrainProbe).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
      dut.clock.step()
      // Cancel a tensor with outstanding work, then verify two complete restarts.
      sendTensor(dut.clock, dut.io.in, input)
      dut.clock.step(12)
      dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
      dut.clock.step()
      for (_ <- 0 until 2) {
        sendTensor(dut.clock, dut.io.in, input)
        var received = 0
        var cycles = 0
        var finished = Vector.empty[Int]
        var activeStage = Option.empty[Int]
        var sourceIsB = false
        var previous: Option[(Vector[BigInt], Vector[Boolean], Boolean)] = None
        while (received < expected.size && cycles < 20000) {
          val index = dut.io.status.stage.peek().litValue.toInt
          if (dut.io.status.stageStarted.peek().litToBoolean) {
            assert(activeStage.isEmpty && index == finished.size)
            dut.io.status.sourceIsB.expect(sourceIsB.B)
            activeStage = Some(index)
          }
          if (dut.io.status.stageFinished.peek().litToBoolean) {
            assert(activeStage.contains(index), s"Stage $index finished at cycle $cycles without its start")
            dut.drained.expect(true.B)
            dut.readBusy.expect(false.B)
            if (!plan.stages(index).skipOnly) sourceIsB = !sourceIsB
            dut.io.status.sourceIsB.expect(sourceIsB.B)
            finished :+= index
            activeStage = None
          }
          val ready = cycles % 5 == 0
          dut.io.out.ready.poke(ready.B)
          if (dut.io.out.valid.peek().litToBoolean) {
            val packet = (dut.io.out.bits.data.map(_.peek().litValue).toVector,
              dut.io.out.bits.laneValid.map(_.peek().litToBoolean).toVector,
              dut.io.out.bits.last.peek().litToBoolean)
            previous.foreach(old => assert(packet == old, "Stalled output changed"))
            for (l <- 0 until p) {
              assert(packet._2(l) == (received + l < expected.size))
              if (packet._2(l)) assert(packet._1(l) == expected(received + l))
            }
            assert(packet._3 == (received + p >= expected.size))
            assert(finished == plan.stages.indices)
            previous = if (ready) None else Some(packet)
            if (ready) received += packet._2.count(identity)
          } else assert(previous.isEmpty)
          dut.clock.step(); cycles += 1
        }
        assert(received == expected.size)
        dut.io.out.ready.poke(false.B)
        dut.clock.step(3)
      }
    }
  }

  // Stall the final mirrored handshake at one real memory ingress. Both
  // endpoints see the same transfer. Memory commit and executor state are
  // observed directly and receive no test overrides.
  private class CompletionProbe(model: QuantizedModel, p: Int, piped: Boolean)
      extends BankedModelExecutor(model, p, NumericalPrecision.Default,
        dualPortActivation = piped, pipelining = piped) {
    require(plan.stages.head.saveToSkip && !plan.stages.head.skipOnly)
    val holdLast = IO(Input(Vec(2, Bool())))
    val acceptedMask = IO(Output(Vec(2, UInt(p.W))))
    val addresses = IO(Output(Vec(2, chiselTypeOf(fabric.io.write.bits.address))))
    val completed = IO(Output(Vec(2, Bool())))
    val retained = IO(Output(Vec(2, Bool())))
    retained(0) := primaryComplete.get
    retained(1) := skipComplete.get
    val drained = IO(Output(Bool()))
    drained := selectedDrained
    for ((memory, d) <- Seq(fabric, skip.get).zipWithIndex) {
      val port = memory.io.write
      when(state === execute && stageIndex === 0.U && holdLast(d) && port.bits.last) {
        port.valid := false.B
        writeDelivery match {
          case Some(delivery) =>
            (if (d == 0) delivery.io.primary else delivery.io.skip).ready := false.B
          case None => stages.head.io.write.ready := false.B
        }
      }
      acceptedMask(d) := Mux(port.fire, port.bits.enable.asUInt, 0.U)
      addresses(d) := port.bits.address
      completed(d) := memory.io.completed
    }
  }

  for ((p, piped) <- Seq(2 -> false, 16 -> true)) {
    it should s"retain mirrored completion in either order and on a common edge at P=$p" in {
      val n = p + 1
      val nodes = Seq(
        RequantizeNode("save", "input", q.copy(tensor = "skip"), RequantizationParams(1)),
        ReLUNode("main", "skip", "main"),
        AddNode("add", q.copy(tensor = "main"), q.copy(tensor = "skip"), q.copy(tensor = "sum"), Seq(n)))
      val input = Vector.tabulate(n)(i => BigInt(i - 1))
      test(new CompletionProbe(fixture(nodes, Seq(n), Seq(n)), p, piped))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        for (blocked <- Seq(None, Some(0), Some(1))) {
          dut.holdLast.zipWithIndex.foreach { case (hold, d) => hold.poke(blocked.contains(d).B) }
          sendTensor(dut.clock, dut.io.in, input)
          var tick = 0
          while (!dut.io.status.stageStarted.peek().litToBoolean && tick < 200) {
            dut.clock.step()
            tick += 1
          }
          dut.io.status.stageStarted.expect(true.B)
          dut.io.status.sourceIsB.expect(false.B)
          dut.clock.step()
          val pulses = Array.fill(2)(-1)
          val written = Seq.fill(2)(scala.collection.mutable.ArrayBuffer.empty[BigInt])
          tick = 0
          while (pulses.contains(-1) && tick < 500) {
            blocked.foreach { d =>
              if (pulses(1 - d) >= 0 && tick == pulses(1 - d) + 3) dut.holdLast(d).poke(false.B)
            }
            dut.io.status.stage.expect(0.U)
            for (d <- pulses.indices) {
              dut.retained(d).expect((pulses(d) >= 0).B)
              val mask = dut.acceptedMask(d).peek().litValue
              for (lane <- 0 until p if mask.testBit(lane))
                written(d) += dut.addresses(d)(lane).peek().litValue
              if (dut.completed(d).peek().litToBoolean) {
                assert(pulses(d) == -1)
                pulses(d) = tick
              }
            }
            dut.io.status.sourceIsB.expect((pulses(0) >= 0).B)
            dut.io.status.stageFinished.expect(pulses.forall(_ >= 0).B)
            if (pulses.forall(_ >= 0)) dut.drained.expect(true.B)
            dut.clock.step()
            tick += 1
          }
          assert(pulses.forall(_ >= 0))
          blocked match {
            case Some(d) => assert(pulses(d) > pulses(1 - d) + 3)
            case None => assert(pulses(0) == pulses(1))
          }
          for (writes <- written) assert(writes.sorted == input.indices.map(BigInt(_)))
          info(s"P=$p blocked=$blocked primary=${pulses(0)} skip=${pulses(1)}")
          dut.io.status.stage.expect(1.U)
          dut.io.status.stageStarted.expect(true.B)
          dut.clock.step()
          dut.retained.foreach(_.expect(false.B))
          receiveTensor(dut.clock, dut.io.out, input.map(x => x + x.max(0)), 2000L, "mirrored completion")
          dut.io.out.ready.poke(false.B)
          dut.clock.step(3)
        }
      }
    }
  }

  for (p <- Seq(2, 4, 8, 16, 32)) {
    it should s"pair identity operands with partial groups, stalls and restart at P=$p" in {
      val n = 7
      val nodes = Seq(
        RequantizeNode("save", "input", q.copy(tensor = "skip"), RequantizationParams(1)),
        RequantizeNode("main", "skip", q.copy(tensor = "main", zeroPoint = -2), RequantizationParams(.5)),
        AddNode("add", q.copy(tensor = "main", scale = 1.5, zeroPoint = -2),
          q.copy(tensor = "skip", scale = .5), q.copy(tensor = "sum", zeroPoint = -5), Seq(n), Some("relu")))
      val input = Seq(-128, -127, -3, -1, 0, 126, 127).map(BigInt(_))
      val expected = input.map { x =>
        val main = clampSigned(divideRoundEven(x, 2) - 2, 8)
        clampSigned((divideRoundEven((main + 2) * 3 + x, 2) - 5).max(-5), 8)
      }
      check(fixture(nodes, Seq(n), Seq(n)), p, input, expected)
    }
  }

  it should "retain paired Add operands through stalls and reset at P16 dual-port with pipelining" in {
    val n = 19
    val nodes = Seq(
      RequantizeNode("save", "input", q.copy(tensor = "skip"), RequantizationParams(1)),
      RequantizeNode("main", "skip", q.copy(tensor = "main", zeroPoint = -2), RequantizationParams(.5)),
      AddNode("add", q.copy(tensor = "main", scale = 1.5, zeroPoint = -2),
        q.copy(tensor = "skip", scale = .5), q.copy(tensor = "sum", zeroPoint = -5), Seq(n), Some("relu")))
    val model = fixture(nodes, Seq(n), Seq(n))
    val stage = SchedulingPlan.build(model).stages.last
    assert(generator.StageScheduler.addOperandPipelinePlan(stage,
      generator.BankedStageScheduler.lanes(stage, 16), enable = true).get.registered)
    val input = (0 until n).map(i => BigInt(i * 13 - 128))
    val expected = input.map { x =>
      val main = clampSigned(divideRoundEven(x, 2) - 2, 8)
      clampSigned((divideRoundEven((main + 2) * 3 + x, 2) - 5).max(-5), 8)
    }
    check(model, 16, input, expected, dual = true, pipelining = true)
  }

  for (p <- Seq(2, 4); dual <- Seq(false, true)) {
    it should s"read packed primary and Skip addresses at P=$p dual=$dual" in {
      val base = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))
      val conv = base.nodes.collectFirst { case n: ConvNode => n }.get
      val shape = Seq(2, 3, 3)
      val wide = q.copy(bits = 32, dataType = "int32")
      val nodes = Seq(conv, ReLUNode("main", conv.outputTensor, "main"),
        AddNode("add", wide.copy(tensor = "main"), wide.copy(tensor = conv.outputTensor),
          q.copy(tensor = "sum"), shape))
      val model = fixture(nodes, Seq(1, 4, 4), shape, base.parameters)
      val plan = SchedulingPlan.build(model, chainOperators = false)
      assert(plan.stages.last.inputStorage == StorageLayout.Packed)
      assert(plan.stages.last.skipStorage.contains(StorageLayout.Packed))
      val input = (1 to 16).map(BigInt(_))
      val expected = for (c <- 1 to 2; y <- 0 until 3; x <- 0 until 3) yield {
        val value = Seq(0, 1, 4, 5).map(o => input(y * 4 + x + o)).sum * c
        clampSigned(value * 2, 8)
      }
      check(model, p, input, expected, chain = false, dual = dual)
    }

    it should s"commit projection Skip without swapping A/B at P=$p dual=$dual" in {
      val base = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))
      val conv = base.nodes.collectFirst { case n: ConvNode => n }.get
      val shape = Seq(2, 3, 3)
      def branch(name: String): Seq[ModelNode] = Seq(conv.copy(name = name, output = s"${name}_acc"),
        RequantizeNode(s"$name/requantize", s"${name}_acc", q.copy(tensor = name), RequantizationParams(1.0 / 16)))
      val model = fixture(branch("projection") ++ branch("main") :+
        AddNode("add", q.copy(tensor = "main"), q.copy(tensor = "projection"), q.copy(tensor = "sum"), shape),
        Seq(1, 4, 4), shape, base.parameters)
      assert(SchedulingPlan.build(model).stages.head.skipOnly)
      val input = (1 to 16).map(BigInt(_))
      val expected = for (c <- 1 to 2; y <- 0 until 3; x <- 0 until 3) yield
        divideRoundEven(Seq(0, 1, 4, 5).map(o => input(y * 4 + x + o)).sum * c, 16) * 2
      check(model, p, input, expected, dual = dual)
    }
  }
}
