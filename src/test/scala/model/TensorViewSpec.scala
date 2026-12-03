package model

import chisel3._
import chiseltest._
import generator.{SchedulingPlan, ModelExecutor}
import org.scalatest.flatspec.AnyFlatSpec
import control.StorageLayout
import java.nio.file.{Files, Paths}
import testutil.RandomTestUtils.writeHex

class TensorViewSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "tensor views over shared activation storage"

  private def fixture(nodes: Seq[ModelNode], input: Seq[Int], output: Seq[Int]): QuantizedModel =
    new QuantizedModel("views", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", 1 +: input, "int8", None)),
      Seq(ModelPort("output", 1 +: output, "int8", Some(nodes.last.outputTensor))), nodes,
      Map("input" -> QuantizationParams(1.0, 0, "int8")), Map.empty)

  private def check(model: QuantizedModel, values: Seq[Int], expected: Seq[Int],
                    expectedStages: Int, eliminateViews: Boolean = true): Unit = {
    assert(SchedulingPlan.build(model, eliminateViews = eliminateViews).stages.size == expectedStages)
    test(new ModelExecutor(model, 1, eliminateViews = eliminateViews))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      var swaps = 0
      var starts = 0
      var finishes = 0
      var source = false
      def tick(): Unit = {
        dut.io.status.sourceIsB.expect(source.B)
        if (dut.io.status.stageStarted.peek().litToBoolean) starts += 1
        if (dut.io.status.stageFinished.peek().litToBoolean) {
          finishes += 1
          swaps += 1
          source = !source
        }
        if (dut.io.out.valid.peek().litToBoolean && dut.io.out.ready.peek().litToBoolean &&
            dut.io.out.bits.last.peek().litToBoolean) source = false
        dut.clock.step()
      }
      def send(): Unit = {
        for ((value, index) <- values.zipWithIndex) {
          dut.io.in.valid.poke(false.B)
          tick()
          dut.io.in.bits.data(0).poke(value.S)
          dut.io.in.bits.laneValid(0).poke(true.B)
          dut.io.in.bits.last.poke((index == values.size - 1).B)
          dut.io.in.valid.poke(true.B)
          while (!dut.io.in.ready.peek().litToBoolean) tick()
          tick()
        }
        dut.io.in.valid.poke(false.B)
      }
      for (_ <- 0 until 2) {
        starts = 0; finishes = 0; swaps = 0
        send()
        for ((value, index) <- expected.zipWithIndex) {
          var waited = 0
          while (!dut.io.out.valid.peek().litToBoolean && waited < 2000) { tick(); waited += 1 }
          assert(waited < 2000)
          assert(finishes == expectedStages)
          for (_ <- 0 until 3) {
            dut.io.out.valid.expect(true.B)
            dut.io.out.bits.data(0).expect(value.S)
            dut.io.out.bits.last.expect((index == expected.size - 1).B)
            tick()
          }
          dut.io.out.ready.poke(true.B)
          tick()
          dut.io.out.ready.poke(false.B)
        }
        assert(starts == expectedStages && swaps == expectedStages)
        dut.io.in.ready.expect(true.B)
      }
      // Reset while a completed tensor's first response is held, then reload.
      send()
      var waited = 0
      while (!dut.io.out.valid.peek().litToBoolean && waited < 2000) { tick(); waited += 1 }
      assert(waited < 2000)
      dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
      source = false
      dut.io.in.ready.expect(true.B)
      send()
      dut.io.out.ready.poke(true.B)
      for (value <- expected) {
        var cycles = 0
        while (!dut.io.out.valid.peek().litToBoolean && cycles < 2000) { tick(); cycles += 1 }
        assert(cycles < 2000)
        dut.io.out.bits.data(0).expect(value.S)
        tick()
      }
    }
  }

  it should "drain consecutive packed input views without stages, writes or ownership swaps" in {
    val nodes = Seq(
      FlattenNode("flat", "input", "flat", Seq(12), FlattenAttributes(1)),
      ReshapeNode("shape", "flat", "shape", Seq(1, 3, 4), Seq(3, 4), 0),
      FlattenNode("final", "shape", "output", Seq(12), FlattenAttributes(1)))
    val model = fixture(nodes, Seq(2, 2, 3), Seq(12))
    val values = Seq(-128, -7, -1, 0, 1, 2, 3, 4, 5, 6, 63, 127)
    check(model, values, values, 0)
    assert(SchedulingPlan.build(model, eliminateViews = false).stages.size == 3)
  }

  it should "apply packed prefix views before memory traversal and preserve a final view" in {
    val q = QuantizedTensorSpec("shape", "int8", 8, true, 1.0, 0)
    val nodes = Seq(
      ReshapeNode("shape", "input", "shape", Seq(1, 1, 3, 4), Seq(1, 3, 4), 0),
      MaxPoolNode("pool", q, q.copy(tensor = "pool"), Seq(1, 2, 3),
        MaxPoolAttributes(Seq(2, 2), Seq(0, 0, 0, 0), Seq(1, 1))),
      FlattenNode("final", "pool", "output", Seq(6), FlattenAttributes(1)))
    check(fixture(nodes, Seq(12), Seq(6)), (0 until 12).toSeq, Seq(5, 6, 7, 9, 10, 11), 1)
  }

  private def spacedBase: QuantizedModel =
    ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))

  private def extend(base: QuantizedModel, tail: Seq[ModelNode], output: Seq[Int],
                     parameters: Map[String, ParameterData] = Map.empty): QuantizedModel =
    new QuantizedModel("spaced_views", base.source, base.parameterFormat, base.inputs,
      Seq(ModelPort("output", 1 +: output, "int8", Some(tail.last.outputTensor))),
      base.nodes ++ tail, base.quantization, base.parameters ++ parameters)

  private val image = (0 until 16).map(i => (i % 7) - 3)
  private def convolved: Seq[Int] = {
    val first = for (y <- 0 until 3; x <- 0 until 3)
      yield (for (ky <- 0 until 2; kx <- 0 until 2) yield image((y + ky) * 4 + x + kx)).sum
    first ++ first.map(_ * 2)
  }

  it should "repeat spaced flattened features in weight order and retain the stored comparison path" in {
    val base = spacedBase
    val weights = Vector.tabulate[BigInt](3 * 18)(i => BigInt((i * 5 + i / 18) % 7 - 3))
    val biases = Vector[BigInt](-1, 2, -3)
    val weightFile = writeHex(weights, 8)
    val biasFile = writeHex(biases, 32)
    try {
      val q = QuantizedTensorSpec("flat2", "int8", 8, true, 1.0, 0)
      val linear = LinearNode("linear", q,
        ParameterSpec("w", weightFile.toString, Seq(3, 18), 54, "int8", 8, true, 1.0, 0),
        ParameterSpec("b", biasFile.toString, Seq(3), 3, "int32", 32, true, 1.0, 0),
        AccumulatorSpec("int32", 32, true, 1.0), "sums", Seq(3), LinearAttributes(1.0, 1.0, 1))
      val tail = Seq(
        FlattenNode("flat", "conv", "flat", Seq(18), FlattenAttributes(1)),
        ReshapeNode("shape", "flat", "shape", Seq(1, 3, 6), Seq(3, 6), 0),
        FlattenNode("flat2", "shape", "flat2", Seq(18), FlattenAttributes(1)),
        linear, RequantizeNode("quant", "sums", q.copy(tensor = "output"), RequantizationParams(1.0)))
      val model = extend(base, tail, Seq(3), Map(
        "w" -> ParameterData("w", weightFile, Seq(3, 18), 8, true, 1.0, 0, weights),
        "b" -> ParameterData("b", biasFile, Seq(3), 32, true, 1.0, 0, biases)))
      val plan = SchedulingPlan.build(model)
      assert(plan.stages.last.inputStorage == StorageLayout.ChannelSpaced(9, 16))
      assert(plan.stages.last.head.input.shape == Seq(18))
      assert(plan.capacity == 32)
      val expected = (0 until 3).map { row =>
        (convolved.zip(weights.slice(row * 18, (row + 1) * 18)).map { case (v, w) => v * w }.sum +
          biases(row)).max(-128).min(127).toInt
      }
      check(model, image, expected, 2)
      check(model, image, expected, 5, eliminateViews = false)
      for (p <- Seq(2, 4); views <- Seq(true, false)) {
        test(new ModelExecutor(model, p, eliminateViews = views))
          .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          dut.clock.setTimeout(0)
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
          for (_ <- 0 until 2) {
            testutil.TestUtils.sendTensor(dut.clock, dut.io.in, image.map(BigInt(_)))
            testutil.TestUtils.receiveTensor(dut.clock, dut.io.out, expected.map(BigInt(_)), 5000,
              s"Spaced Linear P=$p views=$views")
            dut.clock.step(3)
          }
        }
      }
    } finally { Files.deleteIfExists(weightFile); Files.deleteIfExists(biasFile) }
  }

  it should "drain a spaced final view with its original block geometry" in {
    val tail = Seq(FlattenNode("flat", "conv", "output", Seq(18), FlattenAttributes(1)))
    val model = extend(spacedBase, tail, Seq(18))
    assert(SchedulingPlan.build(model).outputStorage == StorageLayout.ChannelSpaced(9, 16))
    check(model, image, convolved, 1)
  }

  it should "retain spaced channel blocks when a reshape changes rows without crossing a block" in {
    val q = QuantizedTensorSpec("shape", "int8", 8, true, 1.0, 0)
    val tail = Seq(
      ReshapeNode("shape", "conv", "shape", Seq(1, 2, 1, 9), Seq(2, 1, 9), 0),
      MaxPoolNode("pool", q, q.copy(tensor = "output"), Seq(2, 1, 7),
        MaxPoolAttributes(Seq(1, 3), Seq(0, 0, 0, 0), Seq(1, 1))))
    val expected = convolved.grouped(9).flatMap(_.sliding(3).map(_.max)).toVector
    check(extend(spacedBase, tail, Seq(2, 1, 7)), image, expected, 2)
  }

  it should "compact before a reshape whose downstream window crosses physical gaps" in {
    val q = QuantizedTensorSpec("positive", "int8", 8, true, 1.0, 0)
    val tail = Seq(
      ReshapeNode("shape", "conv", "shape", Seq(1, 1, 3, 6), Seq(1, 3, 6), 0),
      ReLUNode("positive", "shape", "positive"),
      MaxPoolNode("pool", q, q.copy(tensor = "output"), Seq(1, 3, 6),
        MaxPoolAttributes(Seq(1, 1), Seq(0, 0, 0, 0), Seq(1, 1))))
    val model = extend(spacedBase, tail, Seq(1, 3, 6))
    val plan = SchedulingPlan.build(model)
    assert(plan.stages(1).head.node.isInstanceOf[ReshapeNode])
    assert(plan.stages(1).inputStorage == StorageLayout.ChannelSpaced(9, 16))
    assert(plan.stages(1).outputStorage == StorageLayout.Packed)
    check(model, image, convolved.map(_ max 0), 4)
  }
}
