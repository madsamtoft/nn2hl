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
    val load = new ActivationLoadPort(1, dataWidth)
    val writeConfig = new ActivationWriteConfig(capacity)
    val read = new ActivationReadPort(1, capacity, dataWidth)
    val write = new ActivationWritePort(1, capacity, dataWidth)
    val status = new ActivationMemoryStatus
    val resetTensor = Input(Bool())
  })
  val memoryA = Module(new TensorMemory(capacity, 1, dataWidth, addressedWrites = true))
  val memoryB = Module(new TensorMemory(capacity, 1, dataWidth, addressedWrites = true))
  private val sourceIsB = RegInit(false.B)
  private val lengths = Seq(RegInit(inputLength.U(countWidth.W)), RegInit(capacity.U(countWidth.W)))
  private val addressed = Seq.fill(2)(RegInit(false.B))
  io.status.sourceIsB := sourceIsB
  io.status.sourceFull := Mux(sourceIsB, memoryB.io.full, memoryA.io.full)
  io.load.busy := memoryA.io.written =/= 0.U
  io.load.stream.ready := io.load.active && memoryA.io.write.ready
  io.write.stream.ready := !io.load.active && Mux(sourceIsB, memoryA.io.write.ready, memoryB.io.write.ready)
  io.write.completed := io.write.stream.fire && io.write.stream.bits.last

  private val fetching = RegInit(false.B)
  private val held = RegInit(false.B)
  private val saved = Reg(new TraversalBeat(1, dataWidth))
  private val request = fetching && !held && (!io.read.out.valid || io.read.out.ready)
  private val ready = Mux(sourceIsB, memoryB.io.read.ready, memoryA.io.read.ready)
  private val accepted = request && ready
  private val pending = RegNext(accepted, false.B)
  private val metadata = RegEnable(io.read.request, accepted)
  private val response = Wire(new TraversalBeat(1, dataWidth))
  private val data = Mux(sourceIsB, memoryB.io.read.data(0), memoryA.io.read.data(0))
  private val dataValid = Mux(sourceIsB, memoryB.io.read.dataValid, memoryA.io.read.dataValid)
  response.first := metadata.first
  response.endGroup := metadata.endGroup
  response.last := metadata.last
  response.laneValid := metadata.laneValid
  response.data(0) := Mux(metadata.laneValid(0),
    Mux(metadata.enable(0), data, metadata.paddingValue), 0.S)
  io.read.out.valid := pending || held
  io.read.out.bits := Mux(held, saved, response)
  io.read.advance := accepted
  io.read.busy := fetching || pending || held
  when(pending) { assert(dataValid, "Expected one-cycle RAM response") }
  when(pending && !io.read.out.ready) {
    assert(!held, "Cannot overwrite held response")
    saved := response
    held := true.B
  }
  when(held && io.read.out.fire) { held := false.B }
  when(io.read.start) {
    assert(!io.read.busy, "Cannot restart a busy shared reader")
    fetching := true.B
  }.elsewhen(accepted && io.read.request.last) { fetching := false.B }

  for ((memory, index) <- Seq(memoryA, memoryB).zipWithIndex) {
    val source = sourceIsB === (index == 1).B
    memory.io.length.foreach(_ := lengths(index))
    memory.io.clear := io.resetTensor || (io.writeConfig.start && !source)
    memory.io.writeLayout.get.enabled := addressed(index)
    memory.io.writeLayout.get.address := io.write.address
    memory.io.write.valid := io.write.stream.valid && !io.load.active && !source
    memory.io.write.bits := io.write.stream.bits
    memory.io.read.request := request && source
    memory.io.read.address := io.read.request.address
    memory.io.read.enable := io.read.request.enable
    memory.io.read.release := false.B
    when(io.writeConfig.start && !source) {
      lengths(index) := io.writeConfig.length
      addressed(index) := io.writeConfig.addressed
    }
  }
  when(io.load.active) {
    memoryA.io.write.valid := io.load.stream.valid
    memoryA.io.write.bits := io.load.stream.bits
  }
  when(io.writeConfig.start) {
    assert(io.status.sourceFull, "Entire input must be stored before launching an operation")
    assert(!io.read.busy, "Previous read must finish before launching an operation")
  }
  when(io.write.completed) {
    assert(!io.read.busy || (io.read.out.fire && io.read.out.bits.last),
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
  StreamChecks.assertStable(io.read.out)
}
