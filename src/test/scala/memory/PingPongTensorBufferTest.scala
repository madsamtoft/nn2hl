package memory

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class PingPongTensorBufferTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "PingPongTensorBuffer"

  for ((elements, lanes) <- Seq((1, 4), (7, 3), (8, 2))) {
    it should s"preserve banks, gather conflicts and reset for $elements elements/$lanes lanes" in {
      test(new PingPongTensorBuffer(elements, lanes, 8, 4, useFpgaRam = false)) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.release.poke(false.B)
        dut.io.readEnable.poke(false.B)
        for (p <- 0 until 4) {
          dut.io.readAddress(p).poke(0.U)
          dut.io.readMask(p).poke(false.B)
        }
        dut.clock.step()

        def fill(base: Int): Unit = {
          for (start <- 0 until elements by lanes) {
            dut.io.in.ready.expect(true.B)
            dut.io.in.valid.poke(true.B)
            dut.io.in.bits.last.poke((start + lanes >= elements).B)
            for (lane <- 0 until lanes) {
              dut.io.in.bits.laneValid(lane).poke((start + lane < elements).B)
              dut.io.in.bits.data(lane).poke((base + start + lane).S)
            }
            dut.clock.step()
          }
          dut.io.in.valid.poke(false.B)
        }
        def gather(base: Int, addresses: Seq[Int], masks: Seq[Boolean]): Unit = {
          dut.io.available.expect(true.B)
          for (p <- 0 until 4) {
            dut.io.readAddress(p).poke(addresses(p).U)
            dut.io.readMask(p).poke(masks(p).B)
          }
          dut.io.readEnable.poke(true.B)
          var cycles = 0
          while (!dut.io.readIssuedAll.peek().litToBoolean && cycles < 4) {
            dut.clock.step(); cycles += 1
          }
          dut.io.readIssuedAll.expect(true.B)
          dut.clock.step()
          dut.io.readEnable.poke(false.B)
          for (_ <- 0 until 3) {
            for (p <- 0 until 4) {
              dut.io.readData(p).expect((if (masks(p)) base + addresses(p) else 0).S)
            }
            dut.clock.step()
          }
        }
        def release(): Unit = {
          dut.io.release.poke(true.B); dut.clock.step(); dut.io.release.poke(false.B)
        }
        fill(10)
        fill(40)
        dut.io.in.ready.expect(false.B)
        val addresses = Seq(0, math.min(lanes, elements - 1), elements - 1, 0)
        gather(10, addresses, Seq(true, true, true, false))
        gather(10, Seq.fill(4)(0), Seq.fill(4)(true))
        gather(10, Seq.fill(4)(0), Seq.fill(4)(false))
        release()
        // The freed bank can refill while the second tensor remains active.
        fill(70)
        dut.io.in.ready.expect(false.B)
        gather(40, addresses, Seq.fill(4)(true))
        release()
        gather(70, addresses, Seq.fill(4)(true))
        release()
        dut.io.available.expect(false.B)
        // Reset flushes both ownership flags and any outstanding read tags.
        fill(20)
        dut.io.readMask(0).poke(true.B)
        dut.io.readAddress(0).poke(0.U)
        dut.io.readEnable.poke(true.B)
        dut.clock.step()
        dut.reset.poke(true.B); dut.clock.step()
        dut.io.readEnable.poke(false.B)
        dut.reset.poke(false.B)
        dut.io.available.expect(false.B)
        dut.io.in.ready.expect(true.B)
        fill(30)
        gather(30, addresses, Seq.fill(4)(true))
      }
    }
  }
}
