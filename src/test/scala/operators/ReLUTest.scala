package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random
import testutil.TestUtils._
import config.HardwareConfig._

class ReLUTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "ReLU"

  private val random = new Random(42)
  private def randomInt(min: Int, max: Int): Int = random.nextInt(max - min + 1) + min
  private def randomSigned(bits: Int): BigInt = BigInt(bits, random) - (BigInt(1) << (bits - 1))

  val repetitions = 24
  val randomConfigurations = 5

  // Tensor shapes are streamed one element at a time.
  val fixedConfigurations = Seq(
    Seq(1),
    Seq(4),
    Seq(2, 3),
    Seq(2, 3, 4),
    Seq(1, 8, 26, 26)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val dimensions = randomInt(1, 4)
    Seq.fill(dimensions)(randomInt(1, 5))
  }

  it should "apply ReLU to every stream shape with signed boundaries and held metadata" in {
    test(new ReLU(accumulatorBitWidth)).withAnnotations(testutil.SimulationBackend.select(Seq(
      WriteVcdAnnotation,
      VerilatorBackendAnnotation
    ))) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      for ((shape, testIndex) <- configurations.zipWithIndex) {
        val scenario = s"apply ReLU to shape ${shape.mkString("[", ", ", "]")} - test $testIndex"
        // Keep the long stream, but replace repeated random volume with exact signed edges.
        val runs = if (shape.product == 5408) 2 else repetitions
        info(s"SCENARIO $scenario tensors=$runs length=${shape.product}")
        for (run <- 0 until repetitions) {
          // Consume the original draws even for omitted large repeats, retaining later samples.
          val values = Seq.fill(shape.product)(randomSigned(accumulatorBitWidth))
          if (run < runs) withClue(s"$scenario repetition=$run: ") {
            transferTensor(dut.clock, dut.io.in, dut.io.out, values, values.map(_.max(BigInt(0))), scenario)
          }
        }
      }
      val edges = Seq(-(BigInt(1) << 31), -(BigInt(1) << 31) + 1, BigInt(-1),
        BigInt(0), BigInt(1), (BigInt(1) << 31) - 2, (BigInt(1) << 31) - 1)
      info("SCENARIO signed int32 boundaries with stalled nonfinal and final transfers")
      testutil.ScalarStreamChecks.heldRegisteredTransfers(dut.clock, dut.io.in, dut.io.out,
        edges, edges.map(_.max(BigInt(0))), "ReLU signed boundaries")
    }
  }
}
