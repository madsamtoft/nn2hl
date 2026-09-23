package operators

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import topHelper.DataTypes._
import testHelper.RandomTestUtils._
import org.scalatest.flatspec.AnyFlatSpec

class ReshapeTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Reshape"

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

  val configurations =
    fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
      val a = randomInt(1, 4)
      val b = randomInt(1, 5)
      val c = randomInt(1, 5)

      (
        Seq(a, b, c),
        Seq(a * b, c)
      )
    }

  for (((inputShape, outputShape), testIndex) <- configurations.zipWithIndex) {
    it should s"reshape ${inputShape.mkString("x")} to ${outputShape.mkString("x")} without changing element order - test $testIndex" in {
      test(new Reshape(inputShape, outputShape)
      ).withAnnotations(Seq(VerilatorBackendAnnotation)
      ) { dut =>
        val numElements = inputShape.product

        assert(inputShape.product == outputShape.product)
        assert(dut.io.in.length == numElements)
        assert(dut.io.out.length == numElements)

        for (_ <- 0 until repetitions) {
          val values = Array.fill(numElements)(randomSigned(activationBitWidth))

          // Drive input
          for (i <- 0 until numElements) {
            dut.io.in(i).poke(values(i).S)
          }

          // Reshape must preserve element order
          for (i <- 0 until numElements) {
            dut.io.out(i).expect(values(i).S)
          }
        }
      }
    }
  }
}