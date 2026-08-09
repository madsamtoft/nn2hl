import chisel3._
import chisel3.util._

object Top extends App {
  emitVerilog(
    new Top(),
    Array("--target-dir", "verilog/rtl")
  )
}

class Top extends Module {

}
