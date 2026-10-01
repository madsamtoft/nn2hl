package memory

import chisel3._
import interfaces.TensorReadPort

/**  A single held-request register, with acceptance deferred to the memory.
 *  Capturing the request is NOT an upstream transfer: ready remains low until
 *  the registered request is accepted downstream. Both ports therefore fire
 *  at the same edge, and the memory's one-cycle response passes through without
 *  another data register. The reader must hold its request until that edge.
 *  There is deliberately no flow-through or same-edge refill. A new request
 *  takes one capture cycle before bank service; minimum acceptance spacing is
 *  two cycles. Only address, enable and pending are on the request datapath.
 */
class TensorReadRequestRegister(parallelism: Int, numElements: Int, dataWidth: Int) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(new TensorReadPort(parallelism, numElements, dataWidth))
    val out = new TensorReadPort(parallelism, numElements, dataWidth)
    // Includes the response cycle, so ownership must not change while busy.
    val busy = Output(Bool())
  })

  private val pending = RegInit(false.B)
  private val addresses = Reg(chiselTypeOf(io.in.address))
  private val enables = Reg(chiselTypeOf(io.in.enable))

  when(!pending && io.in.request) {
    addresses := io.in.address
    enables := io.in.enable
    pending := true.B
  }
  when(io.out.fire) { pending := false.B }

  io.out.request := pending
  io.out.address := addresses
  io.out.enable := enables
  io.in.ready := pending && io.out.ready
  io.in.data := io.out.data
  io.in.dataValid := io.out.dataValid
  io.out.release := io.in.release

  private val responseDue = RegNext(io.in.fire, false.B)
  io.busy := pending || responseDue

  when(pending) {
    assert(io.in.request, "Registered tensor request withdrawn before acceptance")
    assert(io.in.address.asUInt === addresses.asUInt && io.in.enable.asUInt === enables.asUInt,
      "Registered tensor request changed before acceptance")
  }
  assert(io.in.fire === io.out.fire, "Tensor request acceptance must coincide at both ports")
  assert(io.out.dataValid === responseDue, "Tensor response must follow acceptance by one cycle")
}
