package generator

import chisel3._
import chisel3.util._
import control.TraversalRequest
import interfaces._
import memory.TensorMemory

/** One shared owner of both activation memories and the read-response register. */
class MemoryHandler(capacity: Int, dataWidth: Int, inputLength: Int, skipCapacity: Option[Int] = None, saveInputToSkip: Boolean = false,
                    activationDepths: Option[(Int, Int)] = None) extends Module {
  private val (depthA, depthB) = activationDepths.getOrElse((capacity, capacity))
  require(depthA >= inputLength && depthA <= capacity && depthB > 0 && depthB <= capacity)
  println(s"Activation memory: A=$depthA words B=$depthB words")
  require(skipCapacity.forall(depth => depth > 0 && depth <= capacity))
  require(!saveInputToSkip || skipCapacity.exists(_ >= inputLength))
  private val countWidth = math.max(1, log2Ceil(capacity + 1))
  val io = IO(new Bundle {
    val load = new ActivationLoadPort(1, dataWidth)
    val writeConfig = new ActivationWriteConfig(capacity)
    val read = new ActivationReadPort(1, capacity, dataWidth)
    val write = new ActivationWritePort(1, capacity, dataWidth)
    val status = new ActivationMemoryStatus
    val resetTensor = Input(Bool())
    // Skip memory handling
    val saveToSkip = Input(Bool()) // Sampled on writeConfig.start
    val skipOnly = Input(Bool())   // Preserve A/B ownership and contents
    val readSkip = Input(Bool())   // Sampled on read.start
    val skipReadAddress = Flipped(Valid(UInt(math.max(1, log2Ceil(capacity)).W)))
    val skipData = Output(SInt(dataWidth.W))
  })
  private val memoryA = Module(new TensorMemory(depthA, 1, dataWidth, addressedWrites = true))
  private val memoryB = Module(new TensorMemory(depthB, 1, dataWidth, addressedWrites = true))
  private val memorySkip = skipCapacity.map { depth => Module(new TensorMemory(depth, 1, dataWidth, addressedWrites = true)) }

  if (skipCapacity.isEmpty) {
    when(io.writeConfig.start) {
      assert(!io.saveToSkip && !io.skipOnly, "Cannot save without Skip memory")
    }
    when(io.read.start) {
      assert(!io.readSkip, "Cannot read without Skip memory")
    }
  }

  private val saveSkip = RegInit(false.B)
  private val onlySkip = RegInit(false.B)
  private val useSkip = RegInit(false.B)
  private val startSkipSave = io.writeConfig.start && io.saveToSkip

  when(io.writeConfig.start) { saveSkip := io.saveToSkip }
  when(io.writeConfig.start) {
    onlySkip := io.skipOnly
    assert(!io.skipOnly || io.saveToSkip, "Skip-only writes require a Skip destination")
  }
  when(io.read.start) { useSkip := io.readSkip }

  private val mirrorWrite = Mux(io.load.active, saveInputToSkip.B, saveSkip)
  private val sourceIsB = RegInit(false.B)
  private val lengths = Seq(RegInit(inputLength.U(countWidth.W)), RegInit(depthB.U(countWidth.W)))
  private val addressed = Seq.fill(2)(RegInit(false.B))
  io.status.sourceIsB := sourceIsB
  io.status.sourceFull := Mux(sourceIsB, memoryB.io.full, memoryA.io.full)
  io.load.busy := memoryA.io.written =/= 0.U

  private val destinationReady = Mux(sourceIsB, memoryA.io.write.ready, memoryB.io.write.ready)
  private val normalWriteReady = Mux(io.load.active, memoryA.io.write.ready, destinationReady)
  private val skipWriteReady = memorySkip.map(_.io.write.ready).getOrElse(false.B)
  private val canWriteNormal = !mirrorWrite || skipWriteReady

  io.load.stream.ready := io.load.active && normalWriteReady && canWriteNormal
  io.write.stream.ready := !io.load.active && Mux(onlySkip, skipWriteReady, normalWriteReady && canWriteNormal)

  io.write.completed := io.write.stream.fire && io.write.stream.bits.last

  private val fetching = RegInit(false.B)
  private val held = RegInit(false.B)
  private val saved = Reg(new TraversalPacket(1, dataWidth))
  private val request = fetching && !held && (!io.read.out.valid || io.read.out.ready)
  private val normalReadReady = Mux(sourceIsB, memoryB.io.read.ready, memoryA.io.read.ready)
  private val skipReadReady = memorySkip.map(_.io.read.ready).getOrElse(false.B)
  private val issueRead = request && (!useSkip || skipReadReady)
  private val accepted = issueRead && normalReadReady
  private val pending = RegNext(accepted, false.B)
  private val metadata = RegEnable(io.read.request, accepted)
  private val response = Wire(new TraversalPacket(1, dataWidth))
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

  private val skipResponse = WireDefault(0.S(dataWidth.W))
  private val savedSkip = Reg(SInt(dataWidth.W))
  when(pending && !io.read.out.ready) { savedSkip := skipResponse }
  io.skipData := Mux(held, savedSkip, skipResponse)

  when(held && io.read.out.fire) { held := false.B }
  when(io.read.start) {
    assert(!io.read.busy, "Cannot restart a busy shared reader")
    fetching := true.B
  }.elsewhen(accepted && io.read.request.last) { fetching := false.B }

  for (((memory, depth), index) <- Seq(memoryA -> depthA, memoryB -> depthB).zipWithIndex) {
    val source = sourceIsB === (index == 1).B
    memory.io.length.foreach(_ := lengths(index))
    memory.io.clear := io.resetTensor || (io.writeConfig.start && !source && !io.skipOnly)
    memory.io.writeLayout.get.enabled := addressed(index)
    memory.io.writeLayout.get.address := io.write.address
    memory.io.write.valid := io.write.stream.valid && !io.load.active && !source && canWriteNormal && !onlySkip
    memory.io.write.bits := io.write.stream.bits
    memory.io.read.request := issueRead && source
    memory.io.read.address := io.read.request.address
    memory.io.read.enable := io.read.request.enable
    memory.io.read.release := false.B
    if (depth < capacity) {
      when(memory.io.read.fire && io.read.request.enable(0)) {
        assert(io.read.request.address(0) < depth.U, "Read address exceeds buffer depth")
      }
      when(memory.io.write.fire && addressed(index) && !io.load.active) {
        assert(io.write.address < depth.U, "Write address exceeds buffer depth")
      }
    }
    when(io.writeConfig.start && !source && !io.skipOnly) {
      assert(io.writeConfig.length <= depth.U, "Tensor length exceeds buffer depth")
      lengths(index) := io.writeConfig.length
      addressed(index) := io.writeConfig.addressed
    }
  }

  memorySkip.foreach { skip =>
    val initialSkipLength = if (saveInputToSkip) inputLength else 1
    val skipLength = RegInit(initialSkipLength.U(countWidth.W))
    val skipAddressed = RegInit(false.B)

    skip.io.clear := io.resetTensor || startSkipSave
    skip.io.length.foreach(_ := skipLength)
    skip.io.writeLayout.get.enabled := skipAddressed && !io.load.active
    skip.io.writeLayout.get.address := io.write.address
    skip.io.write.valid := mirrorWrite && (normalWriteReady || (onlySkip && !io.load.active)) &&
      Mux(io.load.active, io.load.stream.valid, io.write.stream.valid)
    skip.io.write.bits := Mux(io.load.active, io.load.stream.bits, io.write.stream.bits)

    skip.io.read.request := accepted && useSkip
    skip.io.read.address(0) := Mux(io.skipReadAddress.valid, io.skipReadAddress.bits, io.read.request.address(0))
    skip.io.read.enable := io.read.request.enable
    skip.io.read.release := false.B

    when(pending && useSkip) {
      assert(skip.io.read.dataValid, "Expected one-cycle Skip RAM response")
      when(metadata.laneValid(0) && metadata.enable(0)) {
        skipResponse := skip.io.read.data(0)
      }
    }

    when(io.read.start && io.readSkip) {
      assert(skip.io.full, "Skip tensor must be stored before Add starts")
    }

    when(startSkipSave) {
      skipLength := io.writeConfig.length
      skipAddressed := io.writeConfig.addressed
    }

    when(io.resetTensor) {
      skipLength := initialSkipLength.U
      skipAddressed := false.B
    }
  }

  when(io.load.active) {
    memoryA.io.write.valid := io.load.stream.valid && canWriteNormal
    memoryA.io.write.bits := io.load.stream.bits
  }
  when(io.writeConfig.start) {
    assert(io.status.sourceFull, "Entire input must be stored before launching an operation")
    assert(!io.read.busy, "Previous read must finish before launching an operation")
  }
  when(io.write.completed) {
    assert(!io.read.busy || (io.read.out.fire && io.read.out.bits.last),
      "Final write before final input consumption")
    when(!onlySkip) { sourceIsB := !sourceIsB }
  }
  when(io.resetTensor) {
    sourceIsB := false.B
    lengths(0) := inputLength.U
    lengths(1) := depthB.U
    addressed.foreach(_ := false.B)
    fetching := false.B
    held := false.B
    saveSkip := false.B
    onlySkip := false.B
    useSkip := false.B
  }
  StreamChecks.assertStable(io.read.out)
}
