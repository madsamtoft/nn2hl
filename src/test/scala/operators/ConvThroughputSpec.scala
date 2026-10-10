package operators

import chisel3._
import chiseltest._
import controller.ConvChannelAddressHarness
import java.nio.file.Files
import org.scalatest.flatspec.AnyFlatSpec
import testutil.RandomTestUtils.writeHex

class ConvThroughputSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "one reused convolution MAC"

  it should "accept every tap without gaps and write a 2x2 result every four clocks" in {
    val weights = writeHex(Seq.fill(4)(BigInt(1)) ++ Seq.fill(4)(BigInt(2)), 8)
    val biases = writeHex(Seq(BigInt(0), BigInt(0)), 32)
    try {
      test(new ConvChannelAddressHarness(weights.toString, biases.toString))
        .withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation, VerilatorBackendAnnotation))) { dut =>
          dut.clock.setTimeout(0)
          dut.io.in.valid.poke(false.B)
          dut.io.acceptOutput.poke(true.B)
          dut.io.inspectAddress.poke(0.U)
          dut.clock.step()
          for (i <- 0 until 16) {
            dut.io.in.valid.poke(true.B)
            dut.io.in.bits.data(0).poke(i.S)
            dut.io.in.bits.laneValid(0).poke(true.B)
            dut.io.in.bits.last.poke((i == 15).B)
            dut.io.in.ready.expect(true.B)
            dut.clock.step()
          }
          dut.io.in.valid.poke(false.B)
          val first = Seq(10, 14, 18, 26, 30, 34, 42, 46, 50)
          val expected = first ++ first.map(_ * 2)
          val addresses = (0 until 9) ++ (16 until 25)
          var cycle = 0
          var tapCycles = Vector.empty[Int]
          var outputCycles = Vector.empty[Int]
          while (!dut.io.done.peek().litToBoolean && cycle < 150) {
            if (dut.io.tapFire.peek().litToBoolean) tapCycles :+= cycle
            if (dut.io.writeEnable.peek().litToBoolean) {
              val index = outputCycles.size
              assert(index < 18)
              dut.io.writeAddress.expect(addresses(index).U)
              dut.io.writeData.expect(expected(index).S)
              outputCycles :+= cycle
            }
            dut.clock.step()
            cycle += 1
          }
          assert(tapCycles.size == 72 && outputCycles.size == 18)
          assert(tapCycles.sliding(2).forall(pair => pair(1) - pair(0) == 1),
            s"Input bubbles: $tapCycles")
          assert(outputCycles.sliding(2).forall(pair => pair(1) - pair(0) == 4),
            s"Output gaps: $outputCycles")
          assert(outputCycles.head == tapCycles(3) + 2,
            "One parameter-read clock and one registered MAC clock follow the fourth accepted tap")
          info("72 consecutive taps; 18 correctly addressed results exactly four clocks apart")
        }
    } finally {
      Files.deleteIfExists(weights)
      Files.deleteIfExists(biases)
    }
  }
}
