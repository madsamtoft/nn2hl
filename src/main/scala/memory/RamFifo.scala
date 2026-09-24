package memory

import chisel3._
import chisel3.util._
import helpers.{BuildMode, DualPortRAM}

/** FIFO with synchronous RAM storage; depth includes prefetched and pending beats. */
class RamFifo[T <: Data](gen: T, depth: Int, useFpgaRam: Boolean = BuildMode.useFpgaRam) extends Module {
  require(depth > 0)
  require(gen.getWidth > 0, "RamFifo requires a payload with a known, positive width")

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(gen))
    val out = Decoupled(gen)
  })

  private val addressWidth = math.max(1, log2Ceil(depth))
  private val countWidth = math.max(1, log2Ceil(BigInt(depth) + 1))
  private def nextAddress(address: UInt): UInt = Mux(address === (depth - 1).U, 0.U, address + 1.U)

  val ram = Module(new DualPortRAM(UInt(gen.getWidth.W), depth, useFpgaRam))
  val writeAddress = RegInit(0.U(addressWidth.W))
  val readAddress = RegInit(0.U(addressWidth.W))
  val count = RegInit(0.U(countWidth.W))
  val unreadCount = RegInit(0.U(countWidth.W))
  val readPending = RegInit(false.B)

  // One slot drives the output; the other absorbs an already-issued RAM read
  // when the consumer unexpectedly stalls. Reserve space before issuing reads.
  val responses = Reg(Vec(2, gen))
  val responseHead = RegInit(false.B)
  val responseTail = RegInit(false.B)
  val responseCount = RegInit(0.U(2.W))

  io.out.valid := !reset.asBool && responseCount =/= 0.U
  io.out.bits := responses(responseHead.asUInt)
  io.in.ready := !reset.asBool && (count < depth.U || io.out.fire)

  val enqueue = io.in.fire
  val dequeue = io.out.fire
  val reservedResponses = responseCount +& readPending.asUInt
  val issueRead = !reset.asBool && unreadCount =/= 0.U && (reservedResponses < 2.U || dequeue)

  // Port A writes; port B reads. Unrequested q_b values are ignored. In
  // particular, an enqueue into empty RAM is not read until the following cycle.
  ram.io.data_a := io.in.bits.asUInt
  ram.io.addr_a := writeAddress
  ram.io.wren_a := enqueue
  ram.io.data_b := 0.U
  ram.io.addr_b := readAddress
  ram.io.wren_b := false.B
  readPending := issueRead

  when(enqueue) { writeAddress := nextAddress(writeAddress) }
  when(issueRead) { readAddress := nextAddress(readAddress) }
  when(enqueue =/= dequeue) { count := Mux(enqueue, count + 1.U, count - 1.U) }
  when(enqueue =/= issueRead) { unreadCount := Mux(enqueue, unreadCount + 1.U, unreadCount - 1.U) }

  when(readPending) {
    responses(responseTail.asUInt) := ram.io.q_b.asTypeOf(gen)
    responseTail := !responseTail
  }
  when(dequeue) { responseHead := !responseHead }
  when(readPending =/= dequeue) { responseCount := Mux(readPending, responseCount + 1.U, responseCount - 1.U) }

  when(!reset.asBool) {
    assert(count <= depth.U, "RamFifo capacity exceeded")
    assert(reservedResponses <= 2.U, "RamFifo read response has no reserved slot")
    assert(count === (unreadCount +& responseCount +& readPending.asUInt), "RamFifo occupancy mismatch")
    assert(!(issueRead && enqueue && readAddress === writeAddress), "RamFifo requested a read/write collision")
  }
}
