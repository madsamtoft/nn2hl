package helpers

import chisel3._
import chisel3.util._

/** Delay line using DualPortRAM:
 * - Port A: write stream (when en)
 * - Port B: read delayed value
 *
 * Semantics: out behaves like ShiftRegister(in, delay) with an enable.
 */
class RamDelayLine[T <: Data](gen: T, delay: Int) extends Module {
  require(delay >= 0, "delay must be >= 0")

  val io = IO(new Bundle {
    val in  = Input(gen)
    val en  = Input(Bool())
    val out = Output(gen)
  })

  private val zero = 0.U(gen.getWidth.W).asTypeOf(gen)

  if (delay == 0) {
    io.out := io.in
  } else if (delay == 1) {
    // For delay=1, true BRAM read latency makes a pure RAM ring-buffer awkward
    // unless you add cross-port write-first bypass. This is the clean, exact behavior.
    io.out := RegEnable(io.in, zero, io.en)
  } else {
    // Use power-of-two depth so pointer wrap is simple and addresses are always valid
    val depth = 1 << log2Ceil(delay + 1)
    val addrW = log2Ceil(depth)

    val mem = Module(new DualPortRAM(gen, depth))

    val wrPtr = RegInit(0.U(addrW.W))
    when (io.en) { wrPtr := wrPtr + 1.U }

    // Choose address so that RAM's 1-cycle sync read matches ShiftRegister latency
    val rdPtr = (wrPtr - (delay - 1).U)(addrW - 1, 0)

    // Port A: write
    mem.io.data_a := io.in
    mem.io.addr_a := wrPtr
    mem.io.wren_a := io.en

    // Port B: read-only
    mem.io.data_b := zero
    mem.io.addr_b := rdPtr
    mem.io.wren_b := false.B

    // Mask startup garbage until we've written enough entries
    val fillCntW = log2Ceil(delay + 1)
    val fillCnt  = RegInit(0.U(fillCntW.W))
    when (io.en && fillCnt =/= delay.U) { fillCnt := fillCnt + 1.U }
    val valid = (fillCnt === delay.U)

    io.out := Mux(valid, mem.io.q_b, zero)
  }
}

object RamDelayLine {
  def apply[T <: Data](in: T, delay: Int, en: Bool = true.B): T = {
    val m = Module(new RamDelayLine(chiselTypeOf(in), delay))
    m.io.in := in
    m.io.en := en
    m.io.out
  }
}
