package generator

import chisel3._
import chisel3.util._
import control.TraversalRequest
import interfaces._
import memory.TensorMemory

/** One shared owner of both activation memories and the read-response register. */
class MemoryHandler(capacity: Int, dataWidth: Int, inputLength: Int) extends Module {
  private val countWidth = math.max(1, log2Ceil(capacity + 1))
  val io = IO(new Bundle {
    val loading = Input(Bool())
    val load = Flipped(new TensorStreamPort(1, dataWidth))
    val startOperation = Input(Bool())
    val outputLength = Input(UInt(countWidth.W))
    val addressedOutput = Input(Bool())
    val startRead = Input(Bool())
    val descriptor = Input(new TraversalRequest(1, capacity, dataWidth))
    val read = new TraversalStreamPort(1, dataWidth)
    val readAdvance = Output(Bool())
    val readBusy = Output(Bool())
    val write = Flipped(new TensorStreamPort(1, dataWidth))
    val writeAddress = Input(UInt(math.max(1, log2Ceil(capacity)).W))
    val completed = Output(Bool())
    val sourceIsB = Output(Bool())
    val sourceFull = Output(Bool())
    val loadingBusy = Output(Bool())
    val resetTensor = Input(Bool())
  })
  val memoryA = Module(new TensorMemory(capacity, 1, dataWidth, addressedWrites = true))
  val memoryB = Module(new TensorMemory(capacity, 1, dataWidth, addressedWrites = true))
  private val sourceIsB = RegInit(false.B)
  private val lengths = Seq(RegInit(inputLength.U(countWidth.W)), RegInit(capacity.U(countWidth.W)))
  private val addressed = Seq.fill(2)(RegInit(false.B))
  io.sourceIsB := sourceIsB
  io.sourceFull := Mux(sourceIsB, memoryB.io.full, memoryA.io.full)
  io.loadingBusy := memoryA.io.written =/= 0.U
  io.load.ready := io.loading && memoryA.io.write.ready
  io.write.ready := !io.loading && Mux(sourceIsB, memoryA.io.write.ready, memoryB.io.write.ready)
  io.completed := io.write.fire && io.write.bits.last

  private val fetching = RegInit(false.B)
  private val held = RegInit(false.B)
  private val saved = Reg(new TraversalBeat(1, dataWidth))
  private val request = fetching && !held && (!io.read.valid || io.read.ready)
  private val ready = Mux(sourceIsB, memoryB.io.read.ready, memoryA.io.read.ready)
  private val accepted = request && ready
  private val pending = RegNext(accepted, false.B)
  private val metadata = RegEnable(io.descriptor, accepted)
  private val response = Wire(new TraversalBeat(1, dataWidth))
  private val data = Mux(sourceIsB, memoryB.io.read.data(0), memoryA.io.read.data(0))
  private val dataValid = Mux(sourceIsB, memoryB.io.read.dataValid, memoryA.io.read.dataValid)
  response.first := metadata.first
  response.endGroup := metadata.endGroup
  response.last := metadata.last
  response.laneValid := metadata.laneValid
  response.data(0) := Mux(metadata.laneValid(0),
    Mux(metadata.enable(0), data, metadata.paddingValue), 0.S)
  io.read.valid := pending || held
  io.read.bits := Mux(held, saved, response)
  io.readAdvance := accepted
  io.readBusy := fetching || pending || held
  when(pending) { assert(dataValid, "Expected one-cycle RAM response") }
  when(pending && !io.read.ready) {
    assert(!held, "Cannot overwrite held response")
    saved := response
    held := true.B
  }
  when(held && io.read.fire) { held := false.B }
  when(io.startRead) {
    assert(!io.readBusy, "Cannot restart a busy shared reader")
    fetching := true.B
  }.elsewhen(accepted && io.descriptor.last) { fetching := false.B }

  for ((memory, index) <- Seq(memoryA, memoryB).zipWithIndex) {
    val source = sourceIsB === (index == 1).B
    memory.io.length.foreach(_ := lengths(index))
    memory.io.clear := io.resetTensor || (io.startOperation && !source)
    memory.io.writeLayout.get.enabled := addressed(index)
    memory.io.writeLayout.get.address := io.writeAddress
    memory.io.write.valid := io.write.valid && !io.loading && !source
    memory.io.write.bits := io.write.bits
    memory.io.read.request := request && source
    memory.io.read.address := io.descriptor.address
    memory.io.read.enable := io.descriptor.enable
    memory.io.read.release := false.B
    when(io.startOperation && !source) {
      lengths(index) := io.outputLength
      addressed(index) := io.addressedOutput
    }
  }
  when(io.loading) {
    memoryA.io.write.valid := io.load.valid
    memoryA.io.write.bits := io.load.bits
  }
  when(io.startOperation) {
    assert(io.sourceFull, "Entire input must be stored before launching an operation")
    assert(!io.readBusy, "Previous read must finish before launching an operation")
  }
  when(io.completed) {
    assert(!io.readBusy || (io.read.fire && io.read.bits.last),
      "Final write before final input consumption")
    sourceIsB := !sourceIsB
  }
  when(io.resetTensor) {
    sourceIsB := false.B
    lengths(0) := inputLength.U
    lengths(1) := capacity.U
    addressed.foreach(_ := false.B)
    fetching := false.B
    held := false.B
  }
  StreamChecks.assertStable(io.read)
}
