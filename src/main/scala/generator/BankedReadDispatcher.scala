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
class BankedReadDispatcher(capacity: Int, lanes: Int, width: Int, readReservations: Int, depth: Int = 8, withSkip: Boolean = false) extends Module {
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
  val skipAddresses = if (withSkip) Some(IO(Input(Vec(lanes, UInt(math.max(1, log2Ceil(capacity)).W))))) else None
  val skipRead = if (withSkip) Some(IO(new StreamPort(new BankedReadRequest(capacity, lanes, width, 8)))) else None
  val skipResponse = if (withSkip) Some(IO(Flipped(new StreamPort(new BankedReadResponse(lanes, width, 8))))) else None
  val skipData = if (withSkip) Some(IO(Output(Vec(lanes, SInt(width.W))))) else None
  val credit = RegInit(VecInit(Seq.fill(lanes)(0.U(log2Ceil(depth + 1).W))))
  class Request extends Bundle {
    val packet = new BankedReadRequest(capacity, lanes, width, 8)
    val metadata = new Metadata
    val skipAddress = if (withSkip) Some(Vec(lanes, UInt(math.max(1, log2Ceil(capacity)).W))) else None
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
    when(requests.io.deq.fire && !io.response.fire) {
      assert(metadata.io.count < readReservations.U, "Read accepted without a free fabric reservation")
    }
  }
  class Operand extends Bundle {
    val primary = new TraversalPacket(1, width)
    val skip = if (withSkip) Some(SInt(width.W)) else None
  }
  val queues = Seq.fill(lanes)(Module(new Queue(new Operand, depth)))
  val requestAvailable = requests.io.deq.valid && metadata.io.enq.ready && !reset.asBool
  if (withSkip) {
    // Independent fabrics may accept on different clocks. Retain the request
    // until both own it; never retract valid or issue either half twice.
    val primarySent = RegInit(false.B)
    val skipSent = RegInit(false.B)
    io.read.valid := requestAvailable && !primarySent
    skipRead.get.valid := requestAvailable && !skipSent
    skipRead.get.bits := requests.io.deq.bits.packet
    skipRead.get.bits.address := requests.io.deq.bits.skipAddress.get
    requests.io.deq.ready := requestAvailable && (primarySent || io.read.fire) && (skipSent || skipRead.get.fire)
    when(io.read.fire) { primarySent := true.B }
    when(skipRead.get.fire) { skipSent := true.B }
    when(requests.io.deq.fire) { primarySent := false.B; skipSent := false.B }
  } else {
    io.read.valid := requestAvailable
    requests.io.deq.ready := io.read.ready && metadata.io.enq.ready && !reset.asBool
  }
  io.read.bits := requests.io.deq.bits.packet
  metadata.io.enq.valid := requests.io.deq.fire
  metadata.io.enq.bits := requests.io.deq.bits.metadata
  val eligible = VecInit((0 until lanes).map(l => io.requests(l).laneValid(0) && credit(l) < depth.U))
  requests.io.enq.valid := eligible.asUInt.orR && !reset.asBool
  val reserve = requests.io.enq.fire
  requests.io.enq.bits.packet.tag := 0.U
  for (l <- 0 until lanes) {
    requests.io.enq.bits.packet.address(l) := io.requests(l).address(0)
    requests.io.enq.bits.skipAddress.foreach(_(l) := skipAddresses.get(l))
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
  io.response.ready := !reset.asBool && (if (withSkip) metadata.io.deq.valid && skipResponse.get.valid else true.B)
  skipResponse.foreach { response =>
    response.ready := !reset.asBool && metadata.io.deq.valid && io.response.valid
    when(io.response.fire) {
      assert(response.bits.laneValid.asUInt === io.response.bits.laneValid.asUInt,
        "Primary and Skip response masks must match")
    }
  }
  metadata.io.deq.ready := io.response.fire
  when(if (withSkip) io.response.fire else io.response.valid) {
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
    q.io.enq.bits.primary.data(0) := io.response.bits.data(l)
    q.io.enq.bits.primary.laneValid(0) := true.B
    q.io.enq.bits.primary.first := metadata.io.deq.bits.first(l)
    q.io.enq.bits.primary.endGroup := metadata.io.deq.bits.end(l)
    q.io.enq.bits.primary.last := metadata.io.deq.bits.last(l)
    q.io.enq.bits.skip.foreach(_ := skipResponse.get.bits.data(l))
    io.operands(l).valid := q.io.deq.valid
    io.operands(l).bits := q.io.deq.bits.primary
    q.io.deq.ready := io.operands(l).ready
    skipData.foreach(_(l) := q.io.deq.bits.skip.get)
    when(io.advance(l) =/= io.operands(l).fire) {
      credit(l) := Mux(io.advance(l), credit(l) + 1.U, credit(l) - 1.U)
    }
    assert(credit(l) <= depth.U)
    when(io.operands(l).fire) { assert(credit(l) =/= 0.U) }
  }
  io.reserved := credit
  io.busy := requests.io.deq.valid || metadata.io.deq.valid || credit.asUInt.orR
  StreamChecks.assertStable(io.read)
  skipRead.foreach(StreamChecks.assertStable(_))
}
