package memory

import chisel3._
import chisel3.util._
import helpers.DualPortRAM

/** Scalar memory bank: one write port and one synchronous read port.
  * readValid marks readData one clock after an enabled, in-range read request.
  * Writes take effect on the rising edge. Reads during writes are rejected to
  * avoid backend-dependent read/write collision behavior. RAM is not reset;
  * callers must write an address before reading it.
  */
class MEMBlock(val dataW: Int = 32, val N: Int = 8) extends Module {
  require(dataW > 0 && N > 0)
  val addressWidth = math.max(1, log2Ceil(N))
  val io = IO(new Bundle {
    val writeEnable = Input(Bool())
    val writeAddress = Input(UInt(addressWidth.W))
    val writeData = Input(SInt(dataW.W))
    val readEnable = Input(Bool())
    val readAddress = Input(UInt(addressWidth.W))
    val readData = Output(SInt(dataW.W))
    val readValid = Output(Bool())
  })

  val bank = Module(new DualPortRAM(SInt(dataW.W), N))
  val writing = io.writeEnable && io.writeAddress < N.U && !reset.asBool
  val reading = io.readEnable && io.readAddress < N.U && !io.writeEnable && !reset.asBool
  bank.io.wren_a := writing
  bank.io.addr_a := Mux(writing, io.writeAddress, 0.U)
  bank.io.data_a := io.writeData
  bank.io.wren_b := false.B
  bank.io.addr_b := Mux(reading, io.readAddress, 0.U)
  bank.io.data_b := 0.S

  io.readValid := RegNext(reading, false.B)
  io.readData := Mux(io.readValid, bank.io.q_b, 0.S)
}
