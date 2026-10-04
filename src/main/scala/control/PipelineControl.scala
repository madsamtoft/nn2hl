package control

import chisel3._
import chisel3.util._
import interfaces._
import memory.TensorReadRequestRegister

/** Registered access selection, traversal and one outstanding activation read.
  * The executor owns stage/output lifetimes; this controller owns every activation
  * request, response and the latched source-memory selection for a traversal.
  */
class PipelineControl(patterns: Seq[AccessPattern], parallelism: Int, capacity: Int, dataWidth: Int) extends Module {
  require(patterns.nonEmpty && parallelism > 0 && dataWidth > 0)
  private val selectionWidth = math.max(1, log2Ceil(patterns.size))
  val io = IO(new Bundle {
    val start = Input(Bool())
    val selection = Input(UInt(selectionWidth.W))
    val sourceIsB = Input(Bool())
    val activeSelection = Output(UInt(selectionWidth.W))
    val activeSourceIsB = Output(Bool())
    val busy = Output(Bool())
    val done = Output(Bool())
    val memory = new TensorReadPort(parallelism, capacity, dataWidth)
    val out = new TraversalStreamPort(parallelism, dataWidth)
  })
  private val idle :: request :: response :: emit :: Nil = Enum(4)
  private val state = RegInit(idle)
  private val selection = RegInit(0.U(selectionWidth.W))
  private val sourceIsB = RegInit(false.B)
  private val saved = Reg(chiselTypeOf(io.out.bits))
  private val readRequest = Module(new TensorReadRequestRegister(parallelism, capacity, dataWidth))
  io.memory <> readRequest.io.out
  private val traversals = patterns.zipWithIndex.map { case (pattern, index) =>
    val traversal = Module(new TensorTraversal(pattern, parallelism, capacity, dataWidth))
    // Stable source-level names distinguish per-stage engines from access-pattern kinds.
    val kind = pattern match { case _: Sequential => "sequential"; case _: Window => "window" }
    traversal.suggestName(s"traversal_${index}_$kind")
    traversal.io.start := io.start && io.selection === index.U
    traversal.io.advance := readRequest.io.in.fire && selection === index.U
    traversal
  }
  // Memory acceptance advances coordinates. Retain exactly the metadata needed
  // to interpret that request's one-cycle response, independently of the next coordinates.
  private val responseEnable = Reg(Vec(parallelism, Bool()))
  private val responsePadding = Reg(SInt(dataWidth.W))
  private val descriptor = Mux1H(traversals.zipWithIndex.map { case (traversal, index) => (selection === index.U) -> traversal.io.request })
  readRequest.io.in.request := state === request
  readRequest.io.in.address := descriptor.address
  readRequest.io.in.enable := descriptor.enable
  readRequest.io.in.release := false.B
  io.out.valid := state === emit
  io.out.bits := saved
  io.busy := state =/= idle || readRequest.io.busy
  io.done := io.out.fire && saved.last
  io.activeSelection := selection
  io.activeSourceIsB := sourceIsB

  when(io.start) {
    assert(!io.busy, "Cannot replace a traversal with a pending request/response/stream beat")
    assert(io.selection < patterns.size.U, "Unknown traversal selection")
    selection := io.selection
    sourceIsB := io.sourceIsB
    state := request
  }
  when(state === request && readRequest.io.in.fire) {
    responseEnable := descriptor.enable
    responsePadding := descriptor.paddingValue
    saved.laneValid := descriptor.laneValid
    saved.first := descriptor.first
    saved.endGroup := descriptor.endGroup
    saved.last := descriptor.last
    state := response
  }
  when(state === response) {
    assert(readRequest.io.in.dataValid, "Traversal requires the one-cycle TensorMemory response")
    for (lane <- 0 until parallelism) {
      saved.data(lane) := Mux(saved.laneValid(lane), Mux(responseEnable(lane), readRequest.io.in.data(lane), responsePadding), 0.S)
    }
    state := emit
  }
  when(io.out.fire) { state := Mux(saved.last, idle, request) }
  StreamChecks.assertStable(io.out)
}
