package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec
import scala.util.Random
import testutil.TestUtils._
import config.HardwareConfig._

class ReshapeTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Reshape"

  private val random = new Random(42)
  private def randomInt(min: Int, max: Int): Int = random.nextInt(max - min + 1) + min
  private def randomSigned(bits: Int): BigInt = BigInt(bits, random) - (BigInt(1) << (bits - 1))

  val repetitions = 10
  val randomConfigurations = 6

  // input shape, output shape
  val fixedConfigurations = Seq(
    (Seq(2, 3), Seq(6)),
    (Seq(1), Seq(1)),
    (Seq(2, 2, 3), Seq(4, 3)),
    (Seq(3, 4), Seq(2, 2, 3)),
    (Seq(2, 3, 4), Seq(6, 4))
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val a = randomInt(1, 4)
    val b = randomInt(1, 5)
    val c = randomInt(1, 5)
    (Seq(a, b, c), Seq(a * b, c))
  }

  it should "preserve every reshape stream and held metadata" in {
    test(new Reshape(activationBitWidth)).withAnnotations(testutil.SimulationBackend.select(Seq(
      WriteVcdAnnotation,
      VerilatorBackendAnnotation
    ))) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      for (((inputShape, outputShape), testIndex) <- configurations.zipWithIndex) {
        val scenario = s"reshape ${inputShape.mkString("x")} to ${outputShape.mkString("x")} - test $testIndex"
        require(inputShape.product == outputShape.product)
        info(s"SCENARIO $scenario tensors=$repetitions length=${inputShape.product}")
        for (run <- 0 until repetitions) withClue(s"$scenario repetition=$run: ") {
          val values = Seq.fill(inputShape.product)(randomSigned(activationBitWidth))
          transferTensor(dut.clock, dut.io.in, dut.io.out, values, values, scenario)
        }
      }
      info("SCENARIO held nonfinal and final transfers")
      val values = Seq[BigInt](-128, -1, 0, 1, 127)
      testutil.ScalarStreamChecks.heldTransfers(dut.clock, dut.io.in, dut.io.out,
        values, values, "Reshape held metadata")
    }
  }
}
