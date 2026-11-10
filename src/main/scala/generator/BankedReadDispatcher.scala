package generator

import chisel3._
import chisel3.util._
import control.TraversalRequest
import interfaces._
import memory._

object BankedReadDispatcher {
  /** Strict headroom keeps a non-pipelined metadata Queue from becoming full
    * at the fabric's reservation limit, including full retirement/refill.
    */
  def metadataDepth(readReservations: Int): Int = {
    require(readReservations > 0 && readReservations < (1 << 30),
      "Read reservation capacity must be positive and permit power-of-two headroom")
    1 << log2Ceil(readReservations + 1)
  }
}

/** Registered request packing and reserved, independent scalar operand FIFOs.
  * A lane credit is held from request reservation until operator acceptance.
  * Thus every physical response already owns a FIFO entry, even if that lane
  * stalls while other lanes continue. The fabric returns transactions in order.
  */
class BankedReadDispatcher(capacity: Int, lanes: Int, width: Int, readReservations: Int, depth: Int = 8) extends Module {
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
  class Request extends Bundle {
    val packet = new BankedReadRequest(capacity, lanes, width, 8)
    val metadata = new Metadata
  }
  // Neither flow nor pipe: enqueue availability depends only on registered
  // occupancy, never on fabric.ready. Two slots retain one request per cycle
  // in steady state while cutting the fabric -> reservation -> address path.
  val requests = Module(new Queue(new Request, 2, pipe = false, flow = false))
  // Enqueue/dequeue coincide with fabric read/response acceptance. Metadata
  // therefore occupies at most readReservations entries; packing requests and
  // delivered operands lie outside that interval. Shrink unreachable capacity
  // with strict headroom for full retirement/refill. Do not enlarge a smaller
  // queue: its reachable full condition is part of existing admission behavior.
  val metadataDepth = math.min(math.max(4, 2 * lanes),
    BankedReadDispatcher.metadataDepth(readReservations))
  val metadata = Module(new Queue(new Metadata, metadataDepth, pipe = false, flow = false))
  config.Verification {
    assert(metadata.io.count <= readReservations.U, "Traversal metadata exceeded fabric reservations")
    if (metadataDepth > readReservations) {
      assert(metadata.io.enq.ready, "Traversal metadata headroom was lost")
    }
    when(io.read.fire && !io.response.fire) {
      assert(metadata.io.count < readReservations.U, "Read accepted without a free fabric reservation")
    }
  }
  val queues = Seq.fill(lanes)(Module(new Queue(new TraversalBeat(1, width), depth)))
  io.read.valid := requests.io.deq.valid && metadata.io.enq.ready && !reset.asBool
  io.read.bits := requests.io.deq.bits.packet
  requests.io.deq.ready := io.read.ready && metadata.io.enq.ready && !reset.asBool
  metadata.io.enq.valid := io.read.fire
  metadata.io.enq.bits := requests.io.deq.bits.metadata
  val eligible = VecInit((0 until lanes).map(l => io.requests(l).laneValid(0) && credit(l) < depth.U))
  requests.io.enq.valid := eligible.asUInt.orR && !reset.asBool
  val reserve = requests.io.enq.fire
  requests.io.enq.bits.packet.tag := 0.U
  for (l <- 0 until lanes) {
    requests.io.enq.bits.packet.address(l) := io.requests(l).address(0)
    requests.io.enq.bits.packet.enable(l) := eligible(l) && io.requests(l).enable(0)
    requests.io.enq.bits.packet.laneValid(l) := eligible(l)
    requests.io.enq.bits.packet.padding(l) := io.requests(l).paddingValue
    requests.io.enq.bits.metadata.active(l) := eligible(l)
    requests.io.enq.bits.metadata.first(l) := io.requests(l).first
    requests.io.enq.bits.metadata.end(l) := io.requests(l).endGroup
    requests.io.enq.bits.metadata.last(l) := io.requests(l).last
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
  io.busy := requests.io.deq.valid || metadata.io.deq.valid || credit.asUInt.orR
  StreamChecks.assertStable(io.read)
}
