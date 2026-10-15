package operators

import chisel3._
import chiseltest._
import controller.ConvChannelAddressHarness
import firrtl.options.TargetDirAnnotation

import java.nio.file.Files
import org.scalatest.flatspec.AnyFlatSpec
import testutil.RandomTestUtils.writeHex

class ConvThroughputSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Conv_Multiple_Channel_test"

  it should "accept every tap without gaps and write a result every four clocks" in {
    val weights = writeHex(
      Seq.fill(4)(BigInt(1)) ++ Seq.fill(4)(BigInt(2)), // 1, 1, 1, 1, 2, 2, 2, 2
      8
    )
    val biases = writeHex(Seq(BigInt(0), BigInt(0)), 32)

    try {
      test(new ConvChannelAddressHarness(
        weights.toString,
        biases.toString
      )).withAnnotations(testutil.SimulationBackend.select(Seq(
        VerilatorBackendAnnotation,
<<<<<<< Updated upstream
        WriteVcdAnnotation
      ))) { dut =>
=======
        WriteVcdAnnotation,
        TargetDirAnnotation("test_run_dir/Conv/test_ConvTest_Multiple_Channels ")
      )) { dut =>
>>>>>>> Stashed changes
        dut.clock.setTimeout(0)

        dut.io.in.valid.poke(false.B)
        dut.io.acceptOutput.poke(true.B)
        dut.io.inspectAddress.poke(0.U)
        dut.clock.step()

        // Input image:
        //   1  2  3  4
        //   5  6  7  8
        //   9 10 11 12
        //  13 14 15 16
        for (i <- 0 until 16) {
          dut.io.in.valid.poke(true.B)
          dut.io.in.bits.data(0).poke((i + 1).S)
          dut.io.in.bits.laneValid(0).poke(true.B)
          dut.io.in.bits.last.poke((i == 15).B)
          dut.io.in.ready.expect(true.B)
          dut.clock.step()
        }

        dut.io.in.valid.poke(false.B)

        // Channel 0: all kernel weights are 1, bias is 0.
        val first = Seq(
          14, 18, 22,
          30, 34, 38,
          46, 50, 54
        )

        // Channel 1: all kernel weights are 2, bias is 0.
        val expected = first ++ first.map(_ * 2)
        val addresses = (0 until 9) ++ (16 until 25)

        var cycle = 0
        var tapCycles = Vector.empty[Int]
        var outputCycles = Vector.empty[Int]

        while (!dut.io.done.peek().litToBoolean && cycle < 500) {
          if (dut.io.tapFire.peek().litToBoolean) {
            tapCycles :+= cycle
          }

          if (dut.io.writeEnable.peek().litToBoolean) {
            val index = outputCycles.size

            assert(index < expected.size, "Unexpected extra output")

            dut.io.writeAddress.expect(addresses(index).U)
            dut.io.writeData.expect(expected(index).S)

            outputCycles :+= cycle
          }

          dut.clock.step()
          cycle += 1
        }

        dut.io.done.expect(true.B)

        assert(
          tapCycles.size == 72,
          s"Expected 72 accepted taps, got ${tapCycles.size}"
        )
        assert(
          outputCycles.size == 18,
          s"Expected 18 outputs, got ${outputCycles.size}"
        )

        assert(
          tapCycles.sliding(2).forall(pair => pair(1) - pair(0) == 1),
          s"Input bubbles: $tapCycles"
        )
        assert(
          outputCycles.sliding(2).forall(pair => pair(1) - pair(0) == 4),
          s"Output gaps: $outputCycles"
        )
        assert(
          outputCycles.head == tapCycles(3) + 2,
          "Expected the first write two clocks after the fourth accepted tap"
        )

        info(
          "72 consecutive taps; 18 correctly addressed results exactly four clocks apart"
        )
      }
    } finally {
      Files.deleteIfExists(weights)
      Files.deleteIfExists(biases)
    }
  }
}
