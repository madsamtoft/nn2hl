package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import config.HardwareConfig._

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

class ConvTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Conv"

  it should "apply a diagonal 2x2 kernel to a 3x3 input" in {
    val parameterDir = Files.createDirectories(
      Paths.get("test_run_dir", "conv_parameters")
    )

    def writeHex(name: String, values: Seq[Int]): String = {
      val path = parameterDir.resolve(name).toAbsolutePath
      val contents = values.map(_.toHexString).mkString("", "\n", "\n")

      Files.write(
        path,
        contents.getBytes(StandardCharsets.US_ASCII)
      )

      path.toString.replace('\\', '/')
    }

    val weightFile = writeHex("weights.hex", Seq(1, 0, 0, 1))
    val biasFile = writeHex("biases.hex", Seq(0))

    // Input image:        Kernel:       Expected output:
    //   1 2 3               1 0           6  8
    //   4 5 6               0 1          12 14
    //   7 8 9
    //
    // Conv expects window taps, so the tester supplies:
    //   [1, 2, 4, 5] -> 1 + 5 = 6
    //   [2, 3, 5, 6] -> 2 + 6 = 8
    //   [4, 5, 7, 8] -> 4 + 8 = 12
    //   [5, 6, 8, 9] -> 5 + 9 = 14

    test(new generator.StoredConv(
      inChannels = 1,
      outChannels = 1,
      height = 3,
      width = 3,
      kernelSize = 2,
      stride = 1,
      padding = 0,
      weightFile = weightFile,
      biasFile = biasFile
    )).withAnnotations(testutil.SimulationBackend.select(Seq(
      VerilatorBackendAnnotation,
      WriteVcdAnnotation
    ))) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.in.bits.data(0).poke(0.S(activationBitWidth.W))
      dut.io.in.bits.laneValid(0).poke(true.B)
      dut.io.in.bits.first.poke(false.B)
      dut.io.in.bits.endGroup.poke(false.B)
      dut.io.in.bits.last.poke(false.B)
      dut.io.out.ready.poke(true.B)

      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)

      def sendTap(value: Int, first: Boolean, endGroup: Boolean, last: Boolean): Unit = {
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.data(0).poke(value.S(activationBitWidth.W))
        dut.io.in.bits.laneValid(0).poke(true.B)
        dut.io.in.bits.first.poke(first.B)
        dut.io.in.bits.endGroup.poke(endGroup.B)
        dut.io.in.bits.last.poke(last.B)

        dut.io.in.ready.expect(true.B)
        dut.clock.step()

        dut.io.in.valid.poke(false.B)
      }

      def checkWindow(
                       values: Seq[Int],
                       expected: Int,
                       finalWindow: Boolean
                     ): Unit = {
        require(values.length == 4)

        for (i <- values.indices) {
          sendTap(
            value = values(i),
            first = i == 0,
            endGroup = i == 3,
            last = finalWindow && i == 3
          )
        }

        // The final tap is now in the operand register.
        dut.io.out.valid.expect(false.B)
        dut.clock.step()

        // The MAC has processed the final tap.
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.data(0).expect(
          expected.S(accumulatorBitWidth.W)
        )
        dut.io.out.bits.laneValid(0).expect(true.B)
        dut.io.out.bits.last.expect(finalWindow.B)

        // Consume this output before starting the next window.
        dut.clock.step()
        dut.io.out.valid.expect(false.B)
      }

      checkWindow(
        Seq(1, 2, 4, 5),
        expected = 6,
        finalWindow = false
      )

      checkWindow(
        Seq(2, 3, 5, 6),
        expected = 8,
        finalWindow = false
      )

      checkWindow(
        Seq(4, 5, 7, 8),
        expected = 12,
        finalWindow = false
      )

      checkWindow(
        Seq(5, 6, 8, 9),
        expected = 14,
        finalWindow = true
      )

      // Check that no extra outputs appear, 3 clocks.
      for (_ <- 0 until 3) {
        dut.io.out.valid.expect(false.B)
        dut.clock.step()
      }
    }
  }
}
