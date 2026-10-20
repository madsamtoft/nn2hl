package generator

import chisel3._
import chisel3.util._
import control.TraversalRequest
import interfaces._
import memory._

/** Registered request packing and reserved, independent scalar operand FIFOs.
  * A lane credit is held from request reservation until operator acceptance.
  * Thus every physical response already owns a FIFO entry, even if that lane
  * stalls while other lanes continue. The fabric returns transactions in order.
  */
class BankedReadDispatcher(capacity: Int, lanes: Int, width: Int, depth: Int = 8) extends Module {
  require(lanes > 0 && isPow2(lanes) && depth > 0)
  class Metadata extends Bundle {
    val active = Vec(lanes, Bool())
    val first = Vec(lanes, Bool())
    val end = Vec(lanes, Bool())
    val last = Vec(lanes, Bool())
  }
  val io = IO(new Bundle {
    val requests = Input(Vec(lanes, new TraversalRequest(1, capacity, width)))
    val advance = Output(Vec(lanes, Bool()))
    val operands = Vec(lanes, new TraversalStreamPort(1, width))
    val read = new StreamPort(new BankedReadRequest(capacity, lanes, width, 8))
    val response = Flipped(new StreamPort(new BankedReadResponse(lanes, width, 8)))
    val busy = Output(Bool())
    val reserved = Output(Vec(lanes, UInt(log2Ceil(depth + 1).W)))
  })
  val credit = RegInit(VecInit(Seq.fill(lanes)(0.U(log2Ceil(depth + 1).W))))
  val packetValid = RegInit(false.B)
  val packet = Reg(new BankedReadRequest(capacity, lanes, width, 8))
  val packetMetadata = Reg(new Metadata)
  val metadata = Module(new Queue(new Metadata, math.max(4, 2 * lanes)))
  val queues = Seq.fill(lanes)(Module(new Queue(new TraversalBeat(1, width), depth)))
  io.read.valid := packetValid && metadata.io.enq.ready && !reset.asBool
  io.read.bits := packet
  metadata.io.enq.valid := packetValid && io.read.ready && !reset.asBool
  metadata.io.enq.bits := packetMetadata
  when(io.read.fire) { packetValid := false.B }
  val eligible = VecInit((0 until lanes).map(l => io.requests(l).laneValid(0) && credit(l) < depth.U))
  val reserve = (!packetValid || io.read.fire) && eligible.asUInt.orR && !reset.asBool
  when(reserve) {
    packetValid := true.B
    packet.tag := 0.U
    for (l <- 0 until lanes) {
      packet.address(l) := io.requests(l).address(0)
      packet.enable(l) := eligible(l) && io.requests(l).enable(0)
      packet.laneValid(l) := eligible(l)
      packet.padding(l) := io.requests(l).paddingValue
      packetMetadata.active(l) := eligible(l)
      packetMetadata.first(l) := io.requests(l).first
      packetMetadata.end(l) := io.requests(l).endGroup
      packetMetadata.last(l) := io.requests(l).last
    }
  }
  // Every returning lane already owns an operand FIFO entry: credit is reserved
  // before the request and released only when the scalar consumes that operand.
  // Rechecking metadata/queue readiness here is redundant and feeds its RAM-read
  // mux through fabric slot reuse and request reservation back into traversal.
  io.response.ready := !reset.asBool
  metadata.io.deq.ready := io.response.fire
  when(io.response.valid) {
    assert(metadata.io.deq.valid, "Activation return without traversal metadata")
    assert(io.response.bits.tag === 0.U)
    assert(io.response.bits.laneValid.asUInt === metadata.io.deq.bits.active.asUInt)
    for (l <- 0 until lanes) {
      assert(!metadata.io.deq.bits.active(l) || queues(l).io.enq.ready,
        "Reserved operand FIFO capacity was lost")
    }
  }
  for (l <- 0 until lanes) {
    io.advance(l) := reserve && eligible(l)
    val q = queues(l)
    q.io.enq.valid := io.response.fire && metadata.io.deq.bits.active(l)
    q.io.enq.bits.data(0) := io.response.bits.data(l)
    q.io.enq.bits.laneValid(0) := true.B
    q.io.enq.bits.first := metadata.io.deq.bits.first(l)
    q.io.enq.bits.endGroup := metadata.io.deq.bits.end(l)
    q.io.enq.bits.last := metadata.io.deq.bits.last(l)
    io.operands(l) <> q.io.deq
    when(io.advance(l) =/= io.operands(l).fire) {
      credit(l) := Mux(io.advance(l), credit(l) + 1.U, credit(l) - 1.U)
    }
    assert(credit(l) <= depth.U)
    when(io.operands(l).fire) { assert(credit(l) =/= 0.U) }
  }
  io.reserved := credit
  io.busy := packetValid || metadata.io.deq.valid || credit.asUInt.orR
  StreamChecks.assertStable(io.read)
}
