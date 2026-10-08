package model
import chisel3._
import chiseltest._
import generator.ModelExecutor
import model._
import org.scalatest.flatspec.AnyFlatSpec

class SequentialExecutionSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "operation-by-operation execution"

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
        def tick(): Unit = {
          if (dut.io.status.stageStarted.peek().litToBoolean) {
            val index = dut.io.status.stage.peek().litValue.toInt
            assert(index == lastFinished + 1, "Next operation started before previous completion")
            launches :+= index
          }
          if (dut.io.status.stageFinished.peek().litToBoolean)
            lastFinished = dut.io.status.stage.peek().litValue.toInt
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
          assert(lastFinished == model.nodes.size - 1)
          val beat = (0 until lanes).filter(l => dut.io.out.bits.laneValid(l).peek().litToBoolean)
            .map(l => dut.io.out.bits.data(l).peek().litValue.toInt)
          assert(beat == expected.slice(received, received + beat.size))
          tick() // Stall the external output for a cycle.
          dut.io.out.valid.expect(true.B)
          dut.io.out.ready.poke(true.B)
          dut.io.out.bits.last.expect((received + beat.size == expected.size).B)
          tick()
          dut.io.out.ready.poke(false.B)
          received += beat.size
        }
        assert(launches == model.nodes.indices.toVector)
        dut.io.status.done.expect(true.B)
        dut.io.in.ready.expect(true.B)
        tick()
      }
    }
  }

  it should "store pooling, ReLU, flatten and widened results separately, then restart" in {
    check(pool = true, lanes = 1)
  }
  it should "store scalar ReLU results with no overlapping operations" in {
    check(pool = false, lanes = 1)
  }
}
