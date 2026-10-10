package operators

import chisel3._
import chiseltest._
import java.nio.file.Files
import org.scalatest.flatspec.AnyFlatSpec
import testutil.RandomTestUtils.writeHex
import operators.MemoryHarness.ConvMemoryHarness

class ConvSerialSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Serial convolution integration"

  it should "combine scalar traversal, activation memory, weights and biases" in {
    val weights = writeHex(Seq.fill(8)(BigInt(1)) ++ Seq.fill(8)(BigInt(-1)), 8)
    val biases = writeHex(Seq(BigInt(0), BigInt(5)), 32)
    try {
      test(new ConvMemoryHarness(2, 2, 3, 3, 2, 1, 0,
        weights.toString, biases.toString)).withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()
        for (value <- 0 until 18) {
          dut.io.in.valid.poke(true.B)
          dut.io.in.bits.data(0).poke(value.S)
          dut.io.in.bits.laneValid(0).poke(true.B)
          dut.io.in.bits.last.poke((value == 17).B)
          var waited = 0
          while (!dut.io.in.ready.peek().litToBoolean && waited < 100) {
            dut.clock.step(); waited += 1
          }
          assert(waited < 100)
          dut.clock.step()
        }
        dut.io.in.valid.poke(false.B)
        val expected = Seq(52, 60, 76, 84, -47, -55, -71, -79)
        for ((value, index) <- expected.zipWithIndex) {
          var waited = 0
          while (!dut.io.out.valid.peek().litToBoolean && waited < 500) {
            dut.clock.step(); waited += 1
          }
          assert(waited < 500, s"Timed out waiting for convolution result $index")
          dut.io.out.bits.data(0).expect(value.S)
          dut.io.out.bits.laneValid(0).expect(true.B)
          dut.io.out.bits.last.expect((index == expected.size - 1).B)
          dut.clock.step(2)
          dut.io.out.bits.data(0).expect(value.S)
          dut.io.out.ready.poke(true.B)
          dut.clock.step()
          dut.io.out.ready.poke(false.B)
        }
      }
    } finally {
      Files.deleteIfExists(weights)
      Files.deleteIfExists(biases)
    }
  }
}
