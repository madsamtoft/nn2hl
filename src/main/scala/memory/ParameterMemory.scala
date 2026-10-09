package memory

import chisel3._
import chisel3.util.HasBlackBoxResource
import chisel3.util.log2Ceil

/** Single-port synchronous read-only parameter memory initialized from a HEX file. */
class ParameterMemory(dataWidth: Int, depth: Int, initFile: String) extends BlackBox(Map(
  "DATA_WIDTH" -> dataWidth,
  "DEPTH" -> depth,
  "ADDR_WIDTH" -> math.max(1, log2Ceil(depth)),
  "INIT_FILE" -> initFile
)) with HasBlackBoxResource {
  private val addressWidth = math.max(1, log2Ceil(depth))

  val io = IO(new Bundle {
    val clock = Input(Clock())
    val enable = Input(Bool())
    val address = Input(UInt(addressWidth.W))
    val data = Output(UInt(dataWidth.W))
  })

  addResource("/ParameterMemory.v")
}
