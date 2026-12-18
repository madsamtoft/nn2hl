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
class StageWriteDelivery(capacity: Int, lanes: Int, width: Int, groupSize: Int = Int.MaxValue) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(new StreamPort(new StageWritePacket(capacity, lanes, width)))
    val primary = new StreamPort(new BankedWriteRequest(capacity, lanes, width))
    val skip = new StreamPort(new BankedWriteRequest(capacity, lanes, width))
    val busy = Output(Bool())
  })
  // Lockstep slices share admission and retirement. Each holds only its
  // lane range, with two physical entries per range and two packets total.
  val head = Wire(new StageWritePacket(capacity, lanes, width))
  val release = Wire(Bool())
  val slices = (0 until lanes).grouped(groupSize min lanes).map { ids =>
    val q = Module(new Queue(new StageWritePacket(capacity, ids.size, width), 2))
    q.io.enq.valid := io.in.valid && !reset.asBool
    q.io.enq.bits.primary := io.in.bits.primary
    q.io.enq.bits.skip := io.in.bits.skip
    q.io.enq.bits.write.last := io.in.bits.write.last
    for ((lane, i) <- ids.zipWithIndex) {
      val in = q.io.enq.bits.write
      val out = q.io.deq.bits.write
      in.address(i) := io.in.bits.write.address(lane)
      in.data(i) := io.in.bits.write.data(lane)
      in.enable(i) := io.in.bits.write.enable(lane)
      head.write.address(lane) := out.address(i)
      head.write.data(lane) := out.data(i)
      head.write.enable(lane) := out.enable(i)
    }
    q.io.deq.ready := release
    q
  }.toVector
  val packets = slices.head
  for (q <- slices.tail) {
    assert(q.io.enq.ready === packets.io.enq.ready && q.io.deq.valid === packets.io.deq.valid)
  }
  head.primary := packets.io.deq.bits.primary
  head.skip := packets.io.deq.bits.skip
  head.write.last := packets.io.deq.bits.write.last
  io.in.ready := packets.io.enq.ready && !reset.asBool
  val primarySent = RegInit(false.B)
  val skipSent = RegInit(false.B)
  io.primary.valid := packets.io.deq.valid && head.primary && !primarySent && !reset.asBool
  io.skip.valid := packets.io.deq.valid && head.skip && !skipSent && !reset.asBool
  io.primary.bits := head.write
  io.skip.bits := head.write
  release := (!head.primary || primarySent || io.primary.ready) &&
    (!head.skip || skipSent || io.skip.ready) && !reset.asBool
  when(io.primary.fire) { primarySent := true.B }
  when(io.skip.fire) { skipSent := true.B }
  when(packets.io.deq.fire) { primarySent := false.B; skipSent := false.B }
  io.busy := packets.io.deq.valid
  when(io.in.fire) { assert(io.in.bits.primary || io.in.bits.skip, "Write packet has no destination") }
  StreamChecks.assertStable(io.primary)
  StreamChecks.assertStable(io.skip)
}
