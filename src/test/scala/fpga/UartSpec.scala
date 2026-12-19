package fpga

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import testutil.SimulationBackend

class UartSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "UART 8N1 cores"

  private val boardRates = Seq(115200 -> 868, top.FPGATop.DefaultBaudRate -> 100, 5000000 -> 20)

  for ((frequency, baud, divisor) <- (50000000, 115200, 434) +: boardRates.map {
    case (rate, clocks) => (100000000, rate, clocks)
  }) {
    it should s"receive signed-bit patterns at $frequency Hz / $baud baud" in {
      assert(UartTiming.cyclesPerBit(frequency, baud) == divisor)
      test(new UartRx(frequency, baud)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(80000)
        dut.io.rx.poke(true.B)
        dut.io.out.ready.poke(false.B)
        dut.reset.poke(true.B)
        dut.clock.step(4)
        dut.reset.poke(false.B)
        dut.clock.step(4)
        for (value <- Seq(0x55, 0xaa, 0x00, 0xff, 0x80, 0x7f)) {
          val bits = Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0) ++ Seq(true)
          bits.foreach { bit => dut.io.rx.poke(bit.B); dut.clock.step(divisor) }
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.expect(value.U)
          dut.io.framingError.expect(false.B)
          dut.io.overrun.expect(false.B)
          dut.io.out.ready.poke(true.B)
          dut.clock.step()
          dut.io.out.valid.expect(false.B)
          dut.io.out.ready.poke(false.B)
        }
      }
    }
  }

  for ((baud, cpb) <- boardRates) {
    it should s"hold every TX bit for $cpb clocks and finish only after the full stop bit" in {
      test(new UartTx(100000000, baud)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(80000)
        dut.io.in.valid.poke(false.B)
        dut.io.in.bits.poke(0.U)
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        dut.io.tx.expect(true.B)
        dut.io.busy.expect(false.B)
        dut.io.done.expect(false.B)
        // Keep valid high: the next byte must wait until the preceding stop ends.
        for (value <- Seq(0x55, 0x00, 0xff, 0x80)) {
          dut.io.in.ready.expect(true.B)
          dut.io.in.valid.poke(true.B); dut.io.in.bits.poke(value.U)
          dut.clock.step()
          val bits = Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0) ++ Seq(true)
          for (bit <- bits; _ <- 0 until cpb) {
            dut.io.tx.expect(bit.B)
            dut.io.in.ready.expect(false.B)
            dut.io.busy.expect(true.B)
            dut.io.done.expect(false.B)
            dut.clock.step()
          }
          dut.io.tx.expect(true.B)
          dut.io.busy.expect(false.B)
          dut.io.done.expect(true.B)
        }
        dut.io.in.valid.poke(false.B); dut.clock.step()
        dut.io.done.expect(false.B)
        dut.io.in.valid.poke(true.B); dut.clock.step(20)
        dut.reset.poke(true.B); dut.clock.step()
        dut.io.tx.expect(true.B); dut.io.busy.expect(false.B); dut.io.done.expect(false.B)
        dut.io.in.valid.poke(false.B); dut.reset.poke(false.B); dut.clock.step(9000)
        dut.io.tx.expect(true.B); dut.io.done.expect(false.B)
      }
    }

    it should s"reject a short start and retain the two-stage RX sampling latency through reset at $baud baud" in {
      test(new UartRx(100000000, baud)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(40000)
        dut.io.rx.poke(true.B); dut.io.out.ready.poke(false.B)
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        dut.io.rx.poke(false.B); dut.clock.step(10)
        dut.io.rx.poke(true.B); dut.clock.step(cpb * 11)
        dut.io.out.valid.expect(false.B); dut.io.framingError.expect(false.B)
        // Cancel a real frame mid-data, then decode a new complete frame.
        dut.io.rx.poke(false.B); dut.clock.step(cpb * 3)
        dut.reset.poke(true.B); dut.clock.step()
        dut.io.out.valid.expect(false.B)
        dut.io.rx.poke(true.B); dut.reset.poke(false.B); dut.clock.step(cpb * 2)
        dut.io.out.valid.expect(false.B)
        val value = 0xa5
        (Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0)).foreach { bit =>
          dut.io.rx.poke(bit.B); dut.clock.step(cpb)
        }
        dut.io.rx.poke(true.B)
        dut.clock.step(cpb / 2 + 2)
        dut.io.out.valid.expect(false.B)
        dut.clock.step()
        dut.io.out.valid.expect(true.B); dut.io.out.bits.expect(value.U)
        dut.clock.step(cpb * 2)
        dut.io.out.valid.expect(true.B); dut.io.out.bits.expect(value.U)
      }
    }
  }

  it should "pulse framing and overrun errors, preserve stalled data, and refill on consumption" in {
    test(new UartRx(800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(2000)
      dut.io.rx.poke(true.B); dut.io.out.ready.poke(false.B)
      dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
      var framing = 0; var overruns = 0
      def step(n: Int): Unit = for (_ <- 0 until n) {
        dut.clock.step()
        if (dut.io.framingError.peek().litToBoolean) framing += 1
        if (dut.io.overrun.peek().litToBoolean) overruns += 1
      }
      def frame(value: Int, stop: Boolean = true): Unit = {
        (Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0) ++ Seq(stop)).foreach { bit =>
          dut.io.rx.poke(bit.B); step(8)
        }
        dut.io.rx.poke(true.B); step(8)
      }
      frame(0x55, stop = false)
      assert(framing == 1 && overruns == 0)
      dut.io.out.valid.expect(false.B)
      frame(0x80)
      dut.io.out.valid.expect(true.B); dut.io.out.bits.expect(0x80.U)
      frame(0xff)
      assert(framing == 1 && overruns == 1)
      dut.io.out.valid.expect(true.B); dut.io.out.bits.expect(0x80.U)
      // Consume the old byte on precisely the new stop-bit sample edge.
      (Seq(false) ++ (0 until 8).map(i => ((0x7f >> i) & 1) != 0)).foreach { bit =>
        dut.io.rx.poke(bit.B); step(8)
      }
      dut.io.rx.poke(true.B); step(6)
      dut.io.out.bits.expect(0x80.U)
      dut.io.out.ready.poke(true.B); step(1); dut.io.out.ready.poke(false.B)
      dut.io.out.valid.expect(true.B); dut.io.out.bits.expect(0x7f.U)
      assert(framing == 1 && overruns == 1)
      dut.reset.poke(true.B); step(1); dut.reset.poke(false.B); step(10)
      dut.io.out.valid.expect(false.B); dut.io.framingError.expect(false.B); dut.io.overrun.expect(false.B)
    }
  }

  it should "reject unsupported divisors rather than silently changing baud timing" in {
    for ((frequency, baud) <- Seq(0 -> 115200, 100 -> 0, 700 -> 100, 850 -> 100)) {
      intercept[IllegalArgumentException] { UartTiming.cyclesPerBit(frequency, baud) }
    }
  }
}
