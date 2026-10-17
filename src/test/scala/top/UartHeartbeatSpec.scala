package top

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import testutil.SimulationBackend

class UartHeartbeatHarness(periodCycles: Int) extends Module {
  val resetPin = IO(Input(Bool()))
  val rx = IO(Input(Bool()))
  val tx = IO(Output(Bool()))
  val heartbeat = Module(new UartHeartbeatTop(periodCycles))
  heartbeat.FPGA_CLK := clock
  heartbeat.RESET := resetPin
  heartbeat.UART1_RX := rx
  tx := heartbeat.UART1_TX
}

class UartHeartbeatSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "standalone UART heartbeat"

  it should "emit exact 115200/8N1 waveforms immediately, repeat, and restart on reset without RX" in {
    // Accelerate only the silent interval; retain the board's real UART divider.
    val period = 25000
    val cyclesPerBit = 434
    test(new UartHeartbeatHarness(period)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(0)
      var cycle = 0L
      def step(count: Int = 1): Unit = { dut.clock.step(count); cycle += count }
      def start(): Long = {
        var waited = 0
        while (dut.tx.peek().litToBoolean && waited < 8) { step(); waited += 1 }
        dut.tx.expect(false.B)
        cycle
      }
      def frame(value: Int): Unit = {
        val bits = Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0) ++ Seq(true)
        bits.foreach { bit =>
          dut.tx.expect(bit.B)
          step(cyclesPerBit / 2)
          dut.tx.expect(bit.B)
          step(cyclesPerBit - cyclesPerBit / 2 - 1)
          dut.tx.expect(bit.B)
          step()
        }
      }
      def burst(): Long = {
        val began = start()
        Seq(0x55, 0xaa, 0x00, 0xff).zipWithIndex.foreach { case (value, i) =>
          if (i > 0) start()
          frame(value)
        }
        dut.tx.expect(true.B)
        began
      }

      dut.rx.poke(false.B) // A held-low RX must not inhibit the heartbeat.
      dut.resetPin.poke(false.B) // Pro reset button pressed.
      step(8)
      dut.tx.expect(true.B)
      dut.resetPin.poke(true.B) // Pull-up releases reset.
      val first = burst()
      // Check the idle interval and exact configured start-to-start cadence.
      step(1000)
      dut.tx.expect(true.B)
      dut.rx.poke(true.B)
      step((first + period - 1 - cycle).toInt)
      dut.tx.expect(true.B)
      step()
      val second = burst()
      assert(second - first == period, s"Heartbeat period: ${second - first} clocks")

      // Cancel an active frame, hold reset, then verify a new complete burst.
      step((second + period - cycle).toInt)
      dut.tx.expect(false.B)
      step(200)
      dut.resetPin.poke(false.B)
      step()
      dut.tx.expect(true.B)
      step(1000)
      dut.tx.expect(true.B)
      dut.resetPin.poke(true.B)
      burst()
      println(s"UART HEARTBEAT PASS: 55 aa 00 ff, $cyclesPerBit clocks/bit, $period clocks/period, reset restart, RX independent")
    }
  }
}
