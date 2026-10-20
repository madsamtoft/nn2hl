package memory

import chisel3._
import chisel3.util._
import interfaces.{StreamPort, TensorReadPort}

/** Optional P=1 bridge for raw scalar readers. Prefetch while scalar.ready is
  * low; acknowledge only after saving the result, then pulse dataValid exactly
  * one cycle later. This adds request wait time, so the production P=1 executor
  * intentionally keeps its existing MemoryHandler/TensorMemory path.
  * release is forwarded to the owner; it does not discard accepted responses.
  */
class BankedScalarReadAdapter(capacity: Int, dataWidth: Int, tagWidth: Int = 8) extends Module {
  val io = IO(new Bundle {
    val scalar = Flipped(new TensorReadPort(1, capacity, dataWidth))
    val request = new StreamPort(new BankedReadRequest(capacity, 1, dataWidth, tagWidth))
    val response = Flipped(new StreamPort(new BankedReadResponse(1, dataWidth, tagWidth)))
    val release = Output(Bool())
  })
  val idle :: waiting :: acknowledge :: Nil = Enum(3)
  val state = RegInit(idle)
  val saved = Reg(SInt(dataWidth.W))
  val address = Reg(UInt(math.max(1, log2Ceil(capacity)).W))
  val enabled = Reg(Bool())
  io.request.valid := state === idle && io.scalar.request && !reset.asBool
  io.request.bits.address := io.scalar.address
  io.request.bits.enable := io.scalar.enable
  io.request.bits.laneValid(0) := true.B
  io.request.bits.padding(0) := 0.S
  io.request.bits.tag := 0.U
  io.response.ready := state === waiting
  io.scalar.ready := state === acknowledge && !reset.asBool
  io.scalar.dataValid := RegNext(io.scalar.fire, false.B)
  io.scalar.data(0) := Mux(io.scalar.dataValid, saved, 0.S)
  io.release := io.scalar.release
  when(io.request.fire) {
    address := io.scalar.address(0)
    enabled := io.scalar.enable(0)
    state := waiting
  }
  when(state =/= idle) {
    assert(io.scalar.request && io.scalar.address(0) === address && io.scalar.enable(0) === enabled,
      "Scalar request must remain stable until acceptance")
  }
  when(io.response.fire) {
    assert(io.response.bits.tag === 0.U && io.response.bits.laneValid(0))
    saved := io.response.bits.data(0)
    state := acknowledge
  }
  when(io.scalar.fire) { state := idle }
}
