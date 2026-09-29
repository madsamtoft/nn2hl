package stream

import chisel3._
import chisel3.util.Queue
import interfaces.StreamQueueIO

/** Keeps Chisel Queue's implementation behind the project's stream interface.
 * Explicit assignments are the only adapter to its internal ready/valid ports.
 * Default Queue timing (pipe = false, flow = false) is preserved.
 */
class StreamQueue[T <: Data](gen: T, entries: Int) extends Module {
  require(entries > 0)
  val io = IO(new StreamQueueIO(gen))
  private val queue = Module(new Queue(gen, entries))

  queue.io.enq.bits := io.enq.bits
  queue.io.enq.valid := io.enq.valid
  io.enq.ready := queue.io.enq.ready
  io.deq.bits := queue.io.deq.bits
  io.deq.valid := queue.io.deq.valid
  queue.io.deq.ready := io.deq.ready
}
