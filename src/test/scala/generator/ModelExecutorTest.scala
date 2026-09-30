package model

import chisel3._
import chiseltest._
import generator.{ExecutionPlan, ModelExecutor, StagePlan}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import java.nio.file.{Files, Paths}

class ObservedExecutor(model: QuantizedModel, lanes: Int) extends ModelExecutor(model, lanes) {
  val stored = IO(Output(new Bundle {
    val fullA = Bool()
    val fullB = Bool()
    val writtenA = UInt(memoryA.io.written.getWidth.W)
    val writtenB = UInt(memoryB.io.written.getWidth.W)
  }))
  stored.fullA := memoryA.io.full
  stored.fullB := memoryB.io.full
  stored.writtenA := memoryA.io.written
  stored.writtenB := memoryB.io.written
}

class ModelExecutorTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "Fully stored ping-pong execution"

  private def fixture(odd: Boolean): QuantizedModel = {
    val directory = Paths.get("test_run_dir", "staged_parameters")
    Files.createDirectories(directory)
    def parameter(name: String, shape: Seq[Int], bits: Int, values: Seq[Int]): ParameterData = {
      val path = directory.resolve(s"$name.hex")
      val mask = (BigInt(1) << bits) - 1
      Files.writeString(path, values.map(v => {
        val hex = (BigInt(v) & mask).toString(16)
        "0" * (bits / 4 - hex.length) + hex
      }).mkString("", "\n", "\n"))
      ParameterData(name, path, shape, bits, true, 1.0, 0, values.map(BigInt(_)).toVector)
    }
    val parameters = Seq(
      parameter("cw", Seq(1, 1, 1, 1), 8, Seq(2)),
      parameter("cb", Seq(1), 32, Seq(-1)),
      parameter("lw", Seq(2, 6), 8, Seq.fill(6)(1) ++ Seq.fill(6)(-1)),
      parameter("lb", Seq(2), 32, Seq(1, -1))
    ).map(p => p.name -> p).toMap
    def spec(name: String) = {
      val p = parameters(name)
      ParameterSpec(p.name, p.file.toString, p.shape, p.values.size,
        s"int${p.bits}", p.bits, true, 1.0, 0)
    }
    def tensor(name: String) = QuantizedTensorSpec(name, "int8", 8, true, 1.0, 0)
    val nodes = Vector[ModelNode](
      ConvNode("conv", tensor("input"), spec("cw"), spec("cb"),
        AccumulatorSpec("int32", 32, true, 1.0), "acc", Seq(1, 2, 3),
        ConvAttributes(Seq(1, 1), 1, Seq(1, 1), Seq(0, 0, 0, 0), Seq(1, 1))),
      ReLUNode("relu32", "acc", "positive"),
      RequantizeNode("quant8", "positive", tensor("quantized"), RequantizationParams(0.5)),
      ReshapeNode("reshape", "quantized", "reshaped", Seq(1, 6), Seq(1, 6), 0),
      FlattenNode("flatten", "reshaped", "flat", Seq(6), FlattenAttributes(1)),
      LinearNode("linear", tensor("flat"), spec("lw"), spec("lb"),
        AccumulatorSpec("int32", 32, true, 1.0), "linear_acc", Seq(2),
        LinearAttributes(1.0, 1.0, 1)),
      RequantizeNode("linear_quant", "linear_acc", tensor("linear_q"), RequantizationParams(1.0)),
      ReLUNode("relu8", "linear_q", "result")
    ) ++ (if (odd) Vector(ReshapeNode("final_shape", "result", "output", Seq(2), Seq(2), 0)) else Vector.empty)
    new QuantizedModel("staged", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", Seq(1, 1, 2, 3), "int8", None)),
      Seq(ModelPort("output", Seq(1, 2), "int8", Some(nodes.last.outputTensor))),
      nodes, Map("input" -> QuantizationParams(1.0, 0, "int8")), parameters)
  }

  it should "store every MNIST operation and retain its 32-bit intermediates" in {
    val model = ModelLoader.load("simple_mnist_int8")
    val plan = ExecutionPlan.build(model)
    plan.stages.map(_.nodes.head.node) shouldBe model.nodes.toVector
    plan.stages.foreach(_.nodes.size shouldBe 1)
    plan.storageWidth shouldBe 32
    plan.storedTensors.size shouldBe model.nodes.size + 1
    intercept[IllegalArgumentException] {
      StagePlan(0, plan.stages.take(2).flatMap(_.nodes))
    }
  }

  for (lanes <- Seq(1, 3); odd <- Seq(false, true)) {
    it should s"commit every tensor before launching, with $lanes lanes and ${if (odd) "odd" else "even"} swaps" in {
      val model = fixture(odd)
      val plan = ExecutionPlan.build(model)
      test(new ObservedExecutor(model, lanes)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()
        val vectors = Seq(
          (Seq(-70, -2, 0, 1, 3, 100), Seq(103, 0)),
          (Seq(-1, 2, 4, 6, 8, 10), Seq(31, 0))
        )
        for ((input, expected) <- vectors) {
          var sent = 0
          var received = Vector.empty[Int]
          var started = 0
          var finished = 0
          var cycles = 0
          var pendingCommit = Option.empty[Int]
          while (received.size < expected.size && cycles < 5000) {
            val offer = sent < input.size && cycles % 4 != 0
            dut.io.in.valid.poke(offer.B)
            for (lane <- 0 until lanes) {
              dut.io.in.bits.data(lane).poke(input.lift(sent + lane).getOrElse(0).S)
              dut.io.in.bits.laneValid(lane).poke((sent + lane < input.size).B)
            }
            dut.io.in.bits.last.poke((sent + lanes >= input.size).B)
            dut.io.out.ready.poke((cycles > 80 && cycles % 5 == 0).B)
            if (sent < input.size) dut.io.status.stageStarted.expect(false.B)
            pendingCommit.foreach { index =>
              val destinationB = index % 2 == 0
              (if (destinationB) dut.stored.fullB else dut.stored.fullA).expect(true.B)
              (if (destinationB) dut.stored.writtenB else dut.stored.writtenA)
                .expect(plan.stages(index).output.elements.U)
              dut.io.status.stageStarted.expect(false.B)
              dut.io.status.sourceIsB.expect((index % 2 == 1).B)
            }
            pendingCommit = None
            if (dut.io.status.stageStarted.peek().litToBoolean) {
              started shouldBe finished
              dut.io.status.stage.expect(started.U)
              val sourceB = started % 2 == 1
              dut.io.status.sourceIsB.expect(sourceB.B)
              (if (sourceB) dut.stored.fullB else dut.stored.fullA).expect(true.B)
              (if (sourceB) dut.stored.writtenB else dut.stored.writtenA)
                .expect(plan.stages(started).input.elements.U)
              started += 1
            }
            if (dut.io.status.stageFinished.peek().litToBoolean) {
              started shouldBe finished + 1
              dut.io.status.stage.expect(finished.U)
              pendingCommit = Some(finished)
              finished += 1
            }
            if (offer && dut.io.in.ready.peek().litToBoolean) sent += math.min(lanes, input.size - sent)
            if (dut.io.out.valid.peek().litToBoolean && dut.io.out.ready.peek().litToBoolean) {
              started shouldBe plan.stages.size
              finished shouldBe plan.stages.size
              dut.io.status.sourceIsB.expect(odd.B)
              for (lane <- 0 until lanes if dut.io.out.bits.laneValid(lane).peek().litToBoolean) {
                received :+= dut.io.out.bits.data(lane).peek().litValue.toInt
              }
              dut.io.out.bits.last.expect((received.size == expected.size).B)
            }
            dut.clock.step()
            cycles += 1
          }
          received shouldBe expected.toVector
          started shouldBe model.nodes.size
          finished shouldBe model.nodes.size
          dut.io.in.valid.poke(false.B)
          dut.io.in.ready.expect(true.B)
          dut.io.status.sourceIsB.expect(false.B)
          dut.stored.fullA.expect(false.B)
          dut.stored.fullB.expect(false.B)
          dut.clock.step()
        }
      }
    }
  }
}
