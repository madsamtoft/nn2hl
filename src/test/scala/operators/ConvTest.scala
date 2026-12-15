package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import config.HardwareConfig._

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

class ConvTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Conv"

  for (taps <- Seq(1, 4, 18)) {
    it should s"align parameter responses through bubbles stalls and reset taps=$taps" in {
      test(new Conv(taps))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        def activation(i: Int): Int = (i * 37 + 5) % 256 - 128
        def weight(i: Int): Int = (i * 19 + 1) % 256 - 128
        def bias(group: Int): Int = if (group % 2 == 0) Int.MaxValue - group else Int.MinValue + group
        def wrapped(x: BigInt): BigInt = ((x + (BigInt(1) << 31)) & ((BigInt(1) << 32) - 1)) - (BigInt(1) << 31)
        val groups = 12
        val expected = Vector.tabulate(groups)(g => wrapped(BigInt(bias(g)) +
          (0 until taps).map(t => BigInt(activation(g * taps + t)) * weight(g * taps + t)).sum))
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
        dut.parameters.weight.poke(0.S); dut.parameters.bias.poke(0.S)
        dut.clock.step()
        // Cancel a pipeline containing accepted work, then run two complete
        // tensors with a different response on every accepted tap.
        for (run <- 0 until 3) {
          var sent = 0; var received = 0; var tick = 0
          var responseWeight = 0; var responseBias = 0
          var offered = false
          var held: Option[(BigInt, Boolean)] = None
          val limit = if (run == 0) 5 else 5000
          while (received < groups && tick < limit) {
            if (!offered && sent < groups * taps && tick % 7 != 1) offered = true
            dut.io.in.valid.poke(offered.B)
            dut.io.in.bits.data(0).poke(activation(sent).S)
            dut.io.in.bits.laneValid(0).poke(true.B)
            dut.io.in.bits.first.poke((sent % taps == 0).B)
            dut.io.in.bits.endGroup.poke((sent % taps == taps - 1).B)
            dut.io.in.bits.last.poke((sent == groups * taps - 1).B)
            dut.parameters.weight.poke(responseWeight.S)
            dut.parameters.bias.poke(responseBias.S)
            val ready = tick >= 12 && tick % 19 >= 8
            dut.io.out.ready.poke(ready.B)
            // A single tap passes through the input, compute and result registers.
            if (taps == 1 && tick <= 3) dut.io.out.valid.expect((tick == 3).B)
            held.foreach { case (data, last) =>
              dut.io.out.valid.expect(true.B)
              dut.io.out.bits.data(0).expect(data.S); dut.io.out.bits.last.expect(last.B)
            }
            if (dut.io.out.valid.peek().litToBoolean) {
              assert(received < groups)
              dut.io.out.bits.data(0).expect(expected(received).S)
              dut.io.out.bits.laneValid(0).expect(true.B)
              dut.io.out.bits.last.expect((received == groups - 1).B)
              held = if (ready) None else Some(expected(received) -> (received == groups - 1))
              if (ready) received += 1
            } else held = None
            val fire = offered && dut.io.in.ready.peek().litToBoolean
            val nextWeight = if (fire) weight(sent) else 0
            val nextBias = if (fire && sent % taps == 0) bias(sent / taps) else 0
            dut.clock.step()
            responseWeight = nextWeight; responseBias = nextBias
            if (fire) { sent += 1; offered = false }
            tick += 1
          }
          if (run > 0) { assert(received == groups && sent == groups * taps) }
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.out.valid.expect(false.B)
        }
      }
    }
  }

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
      window = control.Window(1, 1, 3, 3, 2, 1, 0),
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

        // The compute register now holds the final tap and its ROM response.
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
