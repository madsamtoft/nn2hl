package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import operators.common.MemoryHarness._

class MaxPoolTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "MaxPool"

  private def referenceMaxPool(input: Seq[Int], inputShape: Seq[Int], kernelShape: Seq[Int],
                               strides: Seq[Int], pads: Seq[Int]): Seq[Int] = {
    val channels = inputShape(0)
    val inputHeight = inputShape(1)
    val inputWidth = inputShape(2)

    val kernelHeight = kernelShape(0)
    val kernelWidth = kernelShape(1)

    val strideHeight = strides(0)
    val strideWidth = strides(1)

    val padTop = pads(0)
    val padLeft = pads(1)
    val padBottom = pads(2)
    val padRight = pads(3)

    val outputHeight = (inputHeight + padTop + padBottom - kernelHeight) / strideHeight + 1
    val outputWidth = (inputWidth + padLeft + padRight - kernelWidth) / strideWidth + 1

    for {
      channel <- 0 until channels
      outputRow <- 0 until outputHeight
      outputCol <- 0 until outputWidth
    } yield {
      val values =
        for {
          kernelRow <- 0 until kernelHeight
          kernelCol <- 0 until kernelWidth
          inputRow = outputRow * strideHeight + kernelRow - padTop
          inputCol = outputCol * strideWidth + kernelCol - padLeft
          if inputRow >= 0 && inputRow < inputHeight
          if inputCol >= 0 && inputCol < inputWidth
        } yield {
          val index = channel * inputHeight * inputWidth + inputRow * inputWidth + inputCol
          input(index)
        }

      values.max
    }
  }

  private def runTest(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int],
                      parallelism: Int, bitWidth: Int, input: Seq[Int]): Unit = {
    val expected = referenceMaxPool(input, inputShape, kernelShape, strides, pads)
    test(new MaxPoolMemoryHarness(inputShape, kernelShape, strides, pads, parallelism, bitWidth)) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)

      var inputIndex = 0
      while (inputIndex < input.length) {
        val remaining = input.length - inputIndex
        for (lane <- 0 until parallelism) {
          val valid = lane < remaining
          val value = if (valid) input(inputIndex + lane) else 0

          dut.io.in.bits.data(lane).poke(value.S)
          dut.io.in.bits.laneValid(lane).poke(valid.B)
        }

        dut.io.in.bits.last.poke((inputIndex + parallelism >= input.length).B)
        dut.io.in.valid.poke(true.B)
        while (!dut.io.in.ready.peek().litToBoolean) {
          dut.clock.step()
        }

        dut.clock.step()
        dut.io.in.valid.poke(false.B)

        inputIndex += parallelism
      }

      dut.io.out.ready.poke(true.B)
      val received = collection.mutable.ArrayBuffer[Int]()
      while (received.length < expected.length) {
        if (dut.io.out.valid.peek().litToBoolean) {
          for (lane <- 0 until parallelism) {
            if (dut.io.out.bits.laneValid(lane).peek().litToBoolean) {
              received += dut.io.out.bits.data(lane).peek().litValue.toInt
            }
          }
        }
        dut.clock.step()
      }
      assert(received.toSeq == expected, s"Expected ${expected.mkString("[", ", ", "]")}, got ${received.mkString("[", ", ", "]")}")
    }
  }

  it should "perform 2x2 max pooling" in {
    val input = Seq(
      1,  2,  3,  4,
      5,  6,  7,  8,
      9, 10, 11, 12,
      13, 14, 15, 16
    )

    runTest(
      inputShape = Seq(1, 4, 4),
      kernelShape = Seq(2, 2),
      strides = Seq(2, 2),
      pads = Seq(0, 0, 0, 0),
      parallelism = 1,
      bitWidth = 8,
      input = input
    )
  }

  it should "support multiple channels" in {
    val input = Seq(
      1, 2, 3,
      4, 5, 6,
      7, 8, 9,

      9, 8, 7,
      6, 5, 4,
      3, 2, 1
    )

    runTest(
      inputShape = Seq(2, 3, 3),
      kernelShape = Seq(2, 2),
      strides = Seq(1, 1),
      pads = Seq(0, 0, 0, 0),
      parallelism = 1,
      bitWidth = 8,
      input = input
    )
  }

  it should "support padding" in {
    val input = Seq(
      1, 2,
      3, 4
    )

    runTest(
      inputShape = Seq(1, 2, 2),
      kernelShape = Seq(2, 2),
      strides = Seq(1, 1),
      pads = Seq(1, 1, 1, 1),
      parallelism = 1,
      bitWidth = 8,
      input = input
    )
  }

  it should "handle an output count that is not a multiple of four" in {
    val input = Seq(
      1, 4, 2,
      3, 8, 5,
      6, 7, 9
    )

    runTest(
      inputShape = Seq(1, 3, 3),
      kernelShape = Seq(2, 2),
      strides = Seq(1, 1),
      pads = Seq(0, 0, 0, 0),
      parallelism = 1,
      bitWidth = 8,
      input = input
    )
  }
  it should "exclude padded zeros when all input values are negative" in {
    runTest(Seq(1, 2, 2), Seq(2, 2), Seq(1, 1), Seq(1, 1, 1, 1), 1, 8, Seq(-9, -3, -7, -5))
  }

}