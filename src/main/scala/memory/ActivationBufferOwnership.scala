package memory

import chisel3._
import chisel3.util._
import interfaces.StreamPort

/** Whole-buffer ownership for banked activation storage. A load fills A and
  * makes it the source; a stage fill writes the opposite buffer and swaps
  * ownership only after every write has committed and every accepted read has
  * been delivered. Single-buffer storage accepts only replacement loads.
  */
private[memory] class ActivationBufferOwnership(capacity: Int, singleBuffer: Boolean) extends Module {
  private val countWidth = math.max(1, log2Ceil(capacity + 1))
  val io = IO(new Bundle {
    val running = Input(Bool())
    val configure = Flipped(new StreamPort(new Bundle {
      val load = Bool()
      val length = UInt(countWidth.W)
    }))
    val readIdle = Input(Bool())
    val writeIdle = Input(Bool())
    val writesDone = Input(Bool())
    val finalQueued = Input(Bool())
    val sourceIsB = Output(Bool())
    val writeToB = Output(Bool())
    val sourceFull = Output(Bool())
    val active = Output(Bool())
    val loading = Output(Bool())
    val readAcceptEnabled = Output(Bool())
    val fillComplete = Output(Bool())
    val completed = Output(Bool())
  })

  val running = io.running
  val sourceIsB = RegInit(false.B)
  val sourceFull = RegInit(false.B)
  val active = RegInit(false.B)
  val loading = RegInit(false.B)
  val completed = RegInit(false.B)
  completed := false.B

  io.sourceIsB := sourceIsB
  io.writeToB := !loading && !sourceIsB
  io.sourceFull := sourceFull
  io.active := active
  io.loading := loading
  io.completed := completed && running
  // A load overwrites the source; a stage fill may read it until its final write queues.
  io.readAcceptEnabled := sourceFull && (!active || (!loading && !io.finalQueued))

  io.configure.ready := running && !active && io.readIdle && io.writeIdle &&
    (if (singleBuffer) io.configure.bits.load else Mux(io.configure.bits.load, !sourceFull, sourceFull))
  when(io.configure.fire) {
    assert(io.configure.bits.length > 0.U && io.configure.bits.length <= capacity.U,
      "Tensor length exceeds capacity")
    if (singleBuffer) {
      assert(io.configure.bits.load, "Single-buffer storage only accepts complete replacement fills")
      sourceFull := false.B
    }
    active := true.B
    loading := io.configure.bits.load
  }

  val fillComplete = running && active && io.writesDone && io.writeIdle && io.readIdle
  io.fillComplete := fillComplete
  when(fillComplete) {
    active := false.B
    completed := true.B
    sourceFull := true.B
    sourceIsB := (if (singleBuffer) false.B else Mux(loading, false.B, !sourceIsB))
  }
}
