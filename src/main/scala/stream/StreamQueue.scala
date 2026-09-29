package stream

import chisel3._
import chisel3.util.log2Ceil
import interfaces.StreamQueueIO

class StreamQueue[T <: Data](gen: T, entries: Int) extends Module {
  require(entries > 0, "StreamQueue must contain at least one entry")

  val io = IO(new StreamQueueIO(gen))

  private val ptrWidth = math.max(1, log2Ceil(entries))
  private val countWidth = math.max(1, log2Ceil(entries + 1))

  private val storage = Reg(Vec(entries, chiselTypeOf(io.enq.bits)))
  private val readPtr = RegInit(0.U(ptrWidth.W))
  private val writePtr = RegInit(0.U(ptrWidth.W))
  private val count = RegInit(0.U(countWidth.W))

  private val empty = count === 0.U
  private val full = count === entries.U

  io.enq.ready := !full
  io.deq.valid := !empty
  io.deq.bits := storage(readPtr)

  private val enqFire = io.enq.valid && io.enq.ready
  private val deqFire = io.deq.valid && io.deq.ready

  private def nextPtr(ptr: UInt): UInt = if (entries == 1) 0.U else Mux(ptr === (entries - 1).U, 0.U, ptr + 1.U)

  when(enqFire) {
    storage(writePtr) := io.enq.bits
    writePtr := nextPtr(writePtr)
  }

  when(deqFire) {
    readPtr := nextPtr(readPtr)
  }

  when(enqFire && !deqFire) {
    count := count + 1.U
  }.elsewhen(!enqFire && deqFire) {
    count := count - 1.U
  }
}