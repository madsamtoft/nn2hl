package model

import chisel3._
import chiseltest._
import config.NumericalPrecision
import control.StorageLayout
import generator.{BankedModelExecutor, SchedulingPlan}
import java.nio.file.Paths
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils.{clampSigned, divideRoundEven, sendTensor}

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
    test(new BankedModelExecutor(model, p, NumericalPrecision.Default, chainOperators = chain,
      dualPortActivation = dual, pipelining = pipelining))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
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
        var previous: Option[(Vector[BigInt], Vector[Boolean], Boolean)] = None
        while (received < expected.size && cycles < 20000) {
          if (dut.io.status.stageFinished.peek().litToBoolean)
            finished :+= dut.io.status.stage.peek().litValue.toInt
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
