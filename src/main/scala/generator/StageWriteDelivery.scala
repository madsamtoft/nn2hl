package generator

import chisel3._
import chisel3.util._
import interfaces.{StreamChecks, StreamPort}
import memory.BankedWriteRequest

/** Destination identity travels with the complete addressed transaction. */
class StageWritePacket(capacity: Int, lanes: Int, width: Int) extends Bundle {
  val write = new BankedWriteRequest(capacity, lanes, width)
  val primary = Bool()
  val skip = Bool()
}

/** One-cycle forward cut, with two retained packets to cut ready feedback.
  * Queue admission uses registered occupancy (no pipe/flow). A second slot is
  * the one-cycle stop allowance; an uninterrupted stream transfers every cycle.
  * Mirroring owns each half until BOTH destinations accept the same packet.
  * This queue is upstream of fabric reservations: it never represents commit.
  */
class StageWriteDelivery(capacity: Int, lanes: Int, width: Int) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(new StreamPort(new StageWritePacket(capacity, lanes, width)))
    val primary = new StreamPort(new BankedWriteRequest(capacity, lanes, width))
    val skip = new StreamPort(new BankedWriteRequest(capacity, lanes, width))
    val busy = Output(Bool())
  })
  val packets = Module(new Queue(new StageWritePacket(capacity, lanes, width), 2,
    pipe = false, flow = false))
  packets.io.enq.valid := io.in.valid && !reset.asBool
  packets.io.enq.bits := io.in.bits
  io.in.ready := packets.io.enq.ready && !reset.asBool
  val primarySent = RegInit(false.B)
  val skipSent = RegInit(false.B)
  val head = packets.io.deq.bits
  io.primary.valid := packets.io.deq.valid && head.primary && !primarySent && !reset.asBool
  io.skip.valid := packets.io.deq.valid && head.skip && !skipSent && !reset.asBool
  io.primary.bits := head.write
  io.skip.bits := head.write
  packets.io.deq.ready := (!head.primary || primarySent || io.primary.ready) &&
    (!head.skip || skipSent || io.skip.ready) && !reset.asBool
  when(io.primary.fire) { primarySent := true.B }
  when(io.skip.fire) { skipSent := true.B }
  when(packets.io.deq.fire) { primarySent := false.B; skipSent := false.B }
  io.busy := packets.io.deq.valid
  when(io.in.fire) { assert(io.in.bits.primary || io.in.bits.skip, "Write packet has no destination") }
  StreamChecks.assertStable(io.primary)
  StreamChecks.assertStable(io.skip)
}
