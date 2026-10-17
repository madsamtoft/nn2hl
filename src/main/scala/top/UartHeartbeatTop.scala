package top

import chisel3._
import chisel3.stage.ChiselStage
import chisel3.util._
import fpga.UartTx

/** Standalone board diagnostic; no model, RX logic or parameter memories.
  * periodCycles is shortened only by simulation. The emitted board image uses
  * Shengteng Pro: 50 MHz, 115200/8N1, active-low RESET, one-second interval.
  */
class UartHeartbeatTop(periodCycles: Int = 50000000) extends RawModule {
  require(periodCycles > 40 * 434 + 8, "Heartbeat period must accommodate all four UART frames")
  val FPGA_CLK = IO(Input(Clock()))
  val RESET = IO(Input(Bool()))
  // Retain the existing board XDC's port; it has no connection to the logic.
  val UART1_RX = IO(Input(Bool()))
  val UART1_TX = IO(Output(Bool()))

  // Pro SW2 pulls RESET low. Retain asynchronous assertion and two-flop release
  // internally, converting the board's active-low signal at this boundary only.
  private val localReset = withClockAndReset(FPGA_CLK, (!RESET).asAsyncReset) {
    val resetMeta = RegInit(true.B)
    val resetSync = RegInit(true.B)
    resetMeta := false.B
    resetSync := resetMeta
    dontTouch(resetMeta)
    dontTouch(resetSync)
    resetSync
  }

  withClockAndReset(FPGA_CLK, localReset) {
    val transmitter = Module(new UartTx(50000000, 115200))
    val period = RegInit(0.U(log2Ceil(periodCycles).W))
    val sending = RegInit(true.B)
    val index = RegInit(0.U(2.W))
    val pattern = VecInit(Seq(0x55, 0xaa, 0x00, 0xff).map(_.U(8.W)))

    when(period === (periodCycles - 1).U) {
      period := 0.U
      sending := true.B
    }.otherwise { period := period + 1.U }

    transmitter.io.in.valid := sending
    transmitter.io.in.bits := pattern(index)
    UART1_TX := transmitter.io.tx
    when(transmitter.io.in.fire) {
      index := index + 1.U
      when(index === 3.U) { sending := false.B }
    }
  }
}

object UartHeartbeatTop extends App {
  require(args.length <= 1, "Usage: runMain top.UartHeartbeatTop [targetDir]")
  val targetDir = args.headOption.getOrElse("generated/diagnostics/uart-heartbeat-shengteng-pro")
  (new ChiselStage).emitSystemVerilog(new UartHeartbeatTop(), Array("--target-dir", targetDir))
}
