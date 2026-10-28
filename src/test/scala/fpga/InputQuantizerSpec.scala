package fpga

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.BeforeAndAfterAll
import org.json4s._
import org.json4s.native.JsonMethods._
import java.nio.file.{Files, Paths}
import scala.sys.process._
import testutil.SimulationBackend
import interfaces._
import top.ModelTop
import model.ModelLoader

class InputQuantizerSpec extends AnyFlatSpec with ChiselScalatestTester with BeforeAndAfterAll {
  behavior of "FPGA external input quantization"
  implicit private val formats: Formats = DefaultFormats
  private lazy val directory = {
    Files.createDirectories(Paths.get("artifacts"))
    Files.createTempDirectory(Paths.get("artifacts"), "quantizer-test-")
  }
  private lazy val fixtures = parse(Seq(sys.env.getOrElse("PYTHON", "python3"), "-B",
    "tests/input_quantization_fixture.py", directory.toString).!!).extract[Seq[JValue]]

  // Clean up only disposable artifacts created by this suite.
  override def afterAll(): Unit = {
    val paths = Files.walk(directory)
    try paths.sorted(java.util.Comparator.reverseOrder()).forEach(path => Files.delete(path))
    finally { paths.close(); super.afterAll() }
  }

  for (index <- 0 until 3) {
    it should s"convert all 256 original ONNX input values with stable stalls for classifier $index" in {
      val table = (fixtures(index) \ "config" \ "lut").extract[Seq[Int]]
      test(new InputQuantizer(table)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        for (_ <- 0 until 2; value <- 0 until 256) {
          dut.io.in.bits.poke(value.U); dut.io.in.valid.poke(true.B)
          dut.io.out.ready.poke(false.B)
          for (_ <- 0 until value % 4) {
            dut.io.in.ready.expect(false.B); dut.io.out.valid.expect(true.B)
            dut.io.out.bits.expect(table(value).U); dut.clock.step()
          }
          dut.io.out.ready.poke(true.B); dut.io.in.ready.expect(true.B)
          dut.io.out.bits.expect(table(value).U); dut.clock.step()
          dut.io.in.valid.poke(false.B); dut.io.out.valid.expect(false.B)
          if (value % 7 == 0) dut.clock.step()
          if (value == 127) { dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B) }
        }
      }
    }
  }

  private class InputHarness(model: String, p: Int, table: Seq[Int]) extends Module {
    val io = IO(new Bundle {
      val in = Flipped(new StreamPort(UInt(8.W)))
      val out = new TensorStreamPort(p, 8)
      val accepted = Output(Bool())
      val quantized = Output(UInt(8.W))
      val cycles = Output(UInt(64.W))
      val measured = Output(Bool())
    })
    val quantizer = Module(new InputQuantizer(table))
    val packer = Module(new BytesToTensor(784, p))
    val network = Module(new ModelTop(model, p))
    quantizer.io.in <> io.in
    packer.io.in <> quantizer.io.out
    network.io.in <> packer.io.out
    io.out <> network.io.out
    io.accepted := packer.io.in.fire
    io.quantized := packer.io.in.bits
    io.cycles := network.inferenceCycles.bits
    io.measured := network.inferenceCycles.valid
  }

  for (p <- Seq(1, 2, 4)) {
    it should s"match the integer model reference and prequantized tensor after reset/repeated raw requests P=$p" in {
      val sample = if (fixtures.size > 3) fixtures.last else fixtures.head
      val table = (sample \ "config" \ "lut").extract[Seq[Int]]
      val raw = (sample \ "raw").extract[Seq[Int]]
      val quantized = (sample \ "quantized").extract[Seq[Int]]
      val expected = (sample \ "expected").extract[Seq[Int]].map(BigInt(_))
      val model = s"${directory.getFileName}/${(sample \ "model").extract[String]}"
      test(new InputHarness(model, p, table)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0) // All input and computation waits below are bounded.
        val inferenceLimit = testutil.TestUtils.timeoutModelCycles(ModelLoader.load(model), 1) * 2L
        def reset(): Unit = {
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
          dut.reset.poke(true.B); dut.clock.step(3); dut.reset.poke(false.B)
        }
        def load(values: Seq[Int], bubbles: Boolean): Unit = {
          for ((value, index) <- values.zipWithIndex) {
            dut.io.in.valid.poke(false.B)
            if (bubbles) dut.clock.step(index % 3)
            dut.io.in.bits.poke(value.U); dut.io.in.valid.poke(true.B)
            var waited = 0
            while (!dut.io.in.ready.peek().litToBoolean && waited < 1000) { dut.clock.step(); waited += 1 }
            assert(waited < 1000, "Input acceptance watchdog")
            dut.io.accepted.expect(true.B)
            dut.io.quantized.expect((quantized(index) & 255).U)
            dut.clock.step()
          }
          dut.io.in.valid.poke(false.B)
        }
        reset(); load(raw.take(117), bubbles = true); reset()
        var baseline = Option.empty[BigInt]
        for (request <- 0 until 2) {
          load(raw, bubbles = request == 1)
          var waited = 0L
          while (!dut.io.out.valid.peek().litToBoolean && waited < inferenceLimit) {
            // Output is stalled, so bounded chunks cannot lose a response.
            val steps = math.min(256L, inferenceLimit - waited).toInt
            dut.clock.step(steps); waited += steps
          }
          assert(waited < inferenceLimit, "Model output watchdog")
          dut.io.measured.expect(true.B)
          val cycles = dut.io.cycles.peek().litValue
          baseline.foreach(old => assert(old == cycles, "Input pauses changed model cycles"))
          baseline = Some(cycles)
          info(s"Raw input model=$model P=$p execution cycles=$cycles")
          testutil.TestUtils.receiveTensor(dut.clock, dut.io.out, expected, inferenceLimit, "raw MNIST")
          dut.clock.step(10)
        }
      }
    }
  }
}
