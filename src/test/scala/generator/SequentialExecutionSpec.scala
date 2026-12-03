package model
import chisel3._
import chiseltest._
import generator.{SchedulingPlan, StageScheduler, ModelExecutor}
import config.NumericalPrecision
import model._
import org.scalatest.flatspec.AnyFlatSpec
import java.nio.file.Paths
import testutil.TestUtils.{clampSigned, divideRoundEven, sendTensor, receiveTensor}

class SequentialExecutionSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "memory-to-memory stage execution"

  private def fixture(pool: Boolean): QuantizedModel = {
    val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
    val shape = if (pool) Seq(2, 2, 3) else Seq(1, 2, 3)
    val elements = if (pool) 4 else 6
    val first: ModelNode = if (pool)
      MaxPoolNode("pool", q, q.copy(tensor = "first"), Seq(2, 1, 2),
        MaxPoolAttributes(Seq(2, 2), Seq(0, 0, 0, 0), Seq(1, 1)))
    else ReLUNode("relu", "input", "first")
    val nodes = Seq(first, ReLUNode("relu2", "first", "positive"),
      FlattenNode("flatten", "positive", "flat", Seq(elements), FlattenAttributes(1)),
      RequantizeNode("widen", "flat", q.copy(tensor = "output", bits = 16, dataType = "int16"),
        RequantizationParams(1.0)))
    new QuantizedModel("sequential_fixture", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", 1 +: shape, "int8", None)),
      Seq(ModelPort("output", Seq(1, elements), "int16", Some("output"))), nodes,
      Map("input" -> QuantizationParams(1.0, 0, "int8")), Map.empty)
  }

  private def check(pool: Boolean, lanes: Int): Unit = {
    val model = fixture(pool)
    val plan = SchedulingPlan.build(model)
    test(new ModelExecutor(model, lanes)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      for (run <- 0 until 2) {
        val values = if (pool) Seq(-9, -3, -1, -8, -2, -4, 1, 2, 3, 6, 7, 8)
                     else Seq(-9, 2, -3, 4, 5, 6)
        val expected = if (pool) Seq(0, 0, 7, 8) else values.map(_ max 0)
        var lastFinished = -1
        var launches = Vector.empty[Int]
        var cycles = 0
        var sourceIsB = false
        def tick(): Unit = {
          dut.io.status.sourceIsB.expect(sourceIsB.B)
          if (dut.io.status.stageStarted.peek().litToBoolean) {
            val index = dut.io.status.stage.peek().litValue.toInt
            assert(index == lastFinished + 1, "Next operation started before previous completion")
            launches :+= index
          }
          if (dut.io.status.stageFinished.peek().litToBoolean) {
            lastFinished = dut.io.status.stage.peek().litValue.toInt
            sourceIsB = !sourceIsB
          }
          if (dut.io.out.valid.peek().litToBoolean && dut.io.out.ready.peek().litToBoolean &&
            dut.io.out.bits.last.peek().litToBoolean)
            sourceIsB = false
          dut.clock.step()
          cycles += 1
          assert(cycles < 3000, "Execution timed out")
        }
        for (offset <- values.indices by lanes) {
          dut.io.in.valid.poke(true.B)
          dut.io.in.bits.last.poke((offset + lanes >= values.size).B)
          for (lane <- 0 until lanes) {
            dut.io.in.bits.laneValid(lane).poke((offset + lane < values.size).B)
            dut.io.in.bits.data(lane).poke(values.lift(offset + lane).getOrElse(0).S)
          }
          while (!dut.io.in.ready.peek().litToBoolean) tick()
          tick()
        }
        dut.io.in.valid.poke(false.B)
        var received = 0
        while (received < expected.size) {
          while (!dut.io.out.valid.peek().litToBoolean) tick()
          // Output is exposed only after every operation's final memory write.
          assert(lastFinished == plan.stages.size - 1)
          val packet = (0 until lanes).filter(l => dut.io.out.bits.laneValid(l).peek().litToBoolean)
            .map(l => dut.io.out.bits.data(l).peek().litValue.toInt)
          assert(packet == expected.slice(received, received + packet.size))
          tick() // Stall the external output for a cycle.
          dut.io.out.valid.expect(true.B)
          dut.io.out.ready.poke(true.B)
          dut.io.out.bits.last.expect((received + packet.size == expected.size).B)
          tick()
          dut.io.out.ready.poke(false.B)
          received += packet.size
        }
        assert(launches == plan.stages.indices.toVector)
        dut.io.status.done.expect(true.B)
        dut.io.in.ready.expect(true.B)
        tick()
      }
    }
  }

  it should "chain pooling and ReLU across a flatten alias and restart" in {
    check(pool = true, lanes = 1)
  }
  it should "chain a sequential-only prefix with no overlapping memory stages" in {
    check(pool = false, lanes = 1)
  }

  private case class Tap(value: BigInt, first: Boolean, end: Boolean, last: Boolean)

  /** Exercise the actual stage ports, including the backpressure hidden by a
    * normally always-ready destination memory in complete-model execution.
    */
  private def transferStage(dut: StageScheduler, taps: Seq[Tap], expected: Seq[BigInt], stalls: Boolean): Int = {
    dut.io.in.valid.poke(false.B)
    dut.io.out.ready.poke(false.B)
    dut.io.control.start.poke(true.B)
    dut.clock.step()
    dut.io.control.start.poke(false.B)
    var sent = 0
    var received = 0
    var cycles = 0
    var inputStalled = false
    var held = Option.empty[(BigInt, Boolean, Boolean)]
    var finalStalls = 0
    while (received < expected.size) {
      val present = sent < taps.size && (!stalls || inputStalled || cycles % 7 != 2)
      dut.io.in.valid.poke(present.B)
      if (sent < taps.size) {
        val tap = taps(sent)
        dut.io.in.bits.data(0).poke(tap.value.S)
        dut.io.in.bits.laneValid(0).poke(true.B)
        dut.io.in.bits.first.poke(tap.first.B)
        dut.io.in.bits.endGroup.poke(tap.end.B)
        dut.io.in.bits.last.poke(tap.last.B)
      }
      val holdFinal = stalls && received == expected.size - 1 && finalStalls < 7
      val ready = !stalls || (!holdFinal && cycles % 13 >= 6)
      dut.io.out.ready.poke(ready.B)
      val valid = dut.io.out.valid.peek().litToBoolean
      held.foreach { case (data, lane, last) =>
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.data(0).expect(data.S)
        dut.io.out.bits.laneValid(0).expect(lane.B)
        dut.io.out.bits.last.expect(last.B)
      }
      dut.io.control.busy.expect(true.B)
      dut.io.control.done.expect((valid && ready && received == expected.size - 1).B)
      if (valid) {
        dut.io.out.bits.data(0).expect(expected(received).S)
        dut.io.out.bits.laneValid(0).expect(true.B)
        dut.io.out.bits.last.expect((received == expected.size - 1).B)
      }
      held = if (valid && !ready) Some((expected(received), true, received == expected.size - 1)) else None
      if (valid && holdFinal) finalStalls += 1
      val inputFire = present && dut.io.in.ready.peek().litToBoolean
      inputStalled = present && !inputFire
      dut.clock.step()
      if (inputFire) sent += 1
      if (valid && ready) received += 1
      cycles += 1
      assert(cycles < 10000, "Chained stage timed out")
    }
    assert(sent == taps.size)
    dut.io.in.valid.poke(false.B)
    dut.io.control.busy.expect(false.B)
    dut.io.control.done.expect(false.B)
    dut.io.out.valid.expect(false.B)
    dut.io.in.ready.expect(false.B)
    dut.clock.step(3)
    dut.io.out.valid.expect(false.B)
    cycles
  }

  private def convFixture: QuantizedModel = {
    val template = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))
    val conv = template.nodes.collectFirst { case c: ConvNode => c }.get.copy(output = "sums")
    val q = QuantizedTensorSpec("output", "int8", 8, true, 0.1, -5)
    val nodes = Seq(conv, ReLUNode("relu", "sums", "positive"),
      RequantizeNode("requant", "positive", q, RequantizationParams(0.5)))
    new QuantizedModel("chained_conv", "test", template.parameterFormat, template.inputs,
      Seq(ModelPort("output", 1 +: conv.outputShape, "int8", Some("output"))), nodes,
      template.quantization, template.parameters)
  }

  it should "stream Conv, ReLU and Requantize through stalls, final drain and repeated starts" in {
    val model = convFixture
    val plan = SchedulingPlan.build(model)
    assert(plan.stages.size == 1 && plan.stages.head.nodes.size == 3)
    val conv = model.nodes.head.asInstanceOf[ConvNode]
    val weights = model.parameter(conv.weight.name).values
    val bias = model.parameter(conv.bias.name).values
    test(new StageScheduler(model, plan.stages.head, 1, NumericalPrecision.Default))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.control.start.poke(false.B)
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()
        for (run <- 0 until 3) {
          val input = (0 until 16).map(i => BigInt((i * 23 + run * 7) % 256 - 128))
          val windows = for (c <- 0 until 2; y <- 0 until 3; x <- 0 until 3) yield {
            val values = for (ky <- 0 until 2; kx <- 0 until 2) yield input((y + ky) * 4 + x + kx)
            val sum = bias(c) + values.zip(weights.slice(c * 4, c * 4 + 4)).map { case (a, b) => a * b }.sum
            (values, clampSigned(divideRoundEven(sum.max(0), 2) - 5, 8))
          }
          val taps = windows.zipWithIndex.flatMap { case ((values, _), output) =>
            values.zipWithIndex.map { case (value, tap) =>
              Tap(value, tap == 0, tap == 3, output == windows.size - 1 && tap == 3)
            }
          }
          if (run == 2) {
            // Fill the chain until its first result is stalled, then abort it.
            dut.io.control.start.poke(true.B)
            dut.clock.step()
            dut.io.control.start.poke(false.B)
            dut.io.out.ready.poke(false.B)
            for (tap <- taps.take(4)) {
              dut.io.in.valid.poke(true.B)
              dut.io.in.bits.data(0).poke(tap.value.S)
              dut.io.in.bits.laneValid(0).poke(true.B)
              dut.io.in.bits.first.poke(tap.first.B)
              dut.io.in.bits.endGroup.poke(tap.end.B)
              dut.io.in.bits.last.poke(tap.last.B)
              while (!dut.io.in.ready.peek().litToBoolean) dut.clock.step()
              dut.clock.step()
            }
            dut.io.in.valid.poke(false.B)
            dut.clock.step(8)
            dut.io.out.valid.expect(true.B)
            dut.io.control.done.expect(false.B)
            dut.reset.poke(true.B)
            dut.clock.step(2)
            dut.reset.poke(false.B)
            dut.clock.step()
            dut.io.out.valid.expect(false.B)
            dut.io.control.busy.expect(false.B)
          }
          transferStage(dut, taps, windows.map(_._2), stalls = run != 0)
        }
      }
  }

  it should "retain intermediate rounding, zero points and Tanh order in a sequential-only stage" in {
    val q = QuantizedTensorSpec("input", "int8", 8, true, 0.125, 3)
    val nodes = Seq(
      RequantizeNode("first", "input", q.copy(tensor = "first", bits = 16, dataType = "int16"), RequantizationParams(0.5), 3),
      RequantizeNode("second", "first", q.copy(tensor = "second"), RequantizationParams(0.5), 3),
      TanhNode("tanh", q.copy(tensor = "second"), q.copy(tensor = "tanh", scale = 1.0 / 64, zeroPoint = -7), Seq(17)),
      ReLUNode("relu", "tanh", "output"))
    val model = new QuantizedModel("chained_elements", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", Seq(1, 17), "int8", None)),
      Seq(ModelPort("output", Seq(1, 17), "int8", Some("output"))), nodes,
      Map("input" -> QuantizationParams(0.125, 3, "int8")), Map.empty)
    val plan = SchedulingPlan.build(model)
    assert(plan.stages.size == 1 && !plan.stages.head.hasMemoryOperator)
    val values = Seq[BigInt](-128, -127, -18, -9, -4, -3, -2, -1, 0, 1, 2, 3, 4, 9, 18, 126, 127)
    val expected = values.map { value =>
      val first = divideRoundEven(value - 3, 2) + 3
      val second = divideRoundEven(first - 3, 2) + 3
      BigInt(math.round(math.tanh((second.toInt - 3) * 0.125) * 64) - 7).max(0)
    }
    test(new StageScheduler(model, plan.stages.head, 1, NumericalPrecision.Default))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.control.start.poke(false.B)
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()
        val taps = values.zipWithIndex.map { case (v, i) => Tap(v, i == 0, i == values.size - 1, i == values.size - 1) }
        val cycles = transferStage(dut, taps, expected, stalls = false)
        assert(cycles == values.size + 4, "Two requantizers must retain four registers and sustain one packet per clock")
        transferStage(dut, taps, expected, stalls = true)
      }
  }

  it should "cancel a partially filled or stalled chain on reset and reload both memories" in {
    val model = convFixture
    val input = (0 until 16).map(i => BigInt(i - 8))
    val expected = for (channel <- 1 to 2; y <- 0 until 3; x <- 0 until 3) yield {
      val sum = (for (ky <- 0 until 2; kx <- 0 until 2) yield input((y + ky) * 4 + x + kx) * channel).sum
      clampSigned(divideRoundEven(sum.max(0), 2) - 5, 8)
    }
    test(new ModelExecutor(model, 1)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      for (delay <- Seq(1, 17, 80, 200)) {
        sendTensor(dut.clock, dut.io.in, input)
        dut.clock.step(delay)
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        dut.clock.step()
        dut.io.status.sourceIsB.expect(false.B)
        dut.io.in.ready.expect(true.B)
        dut.io.out.valid.expect(false.B)
      }
      for (_ <- 0 until 2) {
        sendTensor(dut.clock, dut.io.in, input)
        receiveTensor(dut.clock, dut.io.out, expected, 3000L, "Chained reset and reload")
        dut.io.in.ready.expect(true.B)
        dut.io.status.sourceIsB.expect(false.B)
        dut.clock.step()
      }
    }
  }
}
