package fpga

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import testutil.SimulationBackend

class Uart50MHzSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "115200 baud UART reception at the Pro board's 50 MHz clock"

  it should "receive signed-bit patterns with the 434-clock divisor" in {
    assert(UartTiming.cyclesPerBit(50000000, 115200) == 434)
    test(new UartRx(50000000, 115200)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(40000) // Six 4340-clock frames exceed the default watchdog.
      dut.io.rx.poke(true.B)
      dut.io.out.ready.poke(false.B)
      dut.reset.poke(true.B)
      dut.clock.step(4)
      dut.reset.poke(false.B)
      dut.clock.step(4)
      for (value <- Seq(0x55, 0xaa, 0x00, 0xff, 0x80, 0x7f)) {
        val bits = Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0) ++ Seq(true)
        bits.foreach { bit => dut.io.rx.poke(bit.B); dut.clock.step(434) }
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
