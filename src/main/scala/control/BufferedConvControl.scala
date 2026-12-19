package control

import chisel3._
import chisel3.util._
import config.Verification
import interfaces._
import memory._

/** Refill only missing input rows and prepare the next snapshot independently
  * of replay across every group of output channels. Row tags make stride/padding handling
  * independent of circular-slot numbering. All counters advance on acceptance.
  */
class BufferedConvControl(p: Window, lanes: Int, capacity: Int, width: Int,
                          storage: StorageLayout, inputWidth: Int,
                          pipelineSnapshot: Boolean = false,
                          selection: config.MemoryPipelining.Network = config.MemoryPipelining.bypass) extends Module {
  require(lanes >= 2 && isPow2(lanes))
  require(inputWidth > 0 && inputWidth <= width)
  private def bits(n: Int): Int = math.max(1, log2Ceil(n max 1))
  private val words = (p.width + lanes - 1) / lanes
  private val groups = (p.outChannels + lanes - 1) / lanes
  private val stride = storage.channelStride(Seq(p.inChannels, p.height, p.width)).getOrElse(p.height * p.width)
  val io = IO(new Bundle {
    val start = Input(Bool())
    val read = new StreamPort(new BankedReadRequest(capacity, lanes, width, 8))
    val response = Flipped(new StreamPort(new BankedReadResponse(lanes, width, 8)))
    val valid = Output(Bool())
    val advance = Input(Bool())
    val operand = Output(SInt(inputWidth.W))
    val tap = Output(UInt(bits(p.taps).W))
    val group = Output(UInt(bits(groups).W))
    val position = Output(UInt(bits(p.outputHeight * p.outputWidth).W))
    val drained = Output(Bool())
  })
  val idle :: checkRows :: loadRow :: waitRow :: snapshotRequest :: snapshotDrain :: waitFree :: done :: Nil = Enum(8)
  val state = RegInit(idle)
  val ox = RegInit(0.U(bits(p.outputWidth).W))
  val oy = RegInit(0.U(bits(p.outputHeight).W))
  val scan = RegInit(0.U(bits(p.kernelHeight).W))
  val tags = Reg(Vec(p.kernelHeight, UInt(bits(p.height).W)))
  val populated = RegInit(VecInit(Seq.fill(p.kernelHeight)(false.B)))
  val slot = RegInit(0.U(bits(p.kernelHeight).W))
  val loadChannel = RegInit(0.U(bits(p.inChannels).W))
  val loadWord = RegInit(0.U(bits(words).W))
  val ic = RegInit(0.U(bits(p.inChannels).W))
  val ky = RegInit(0.U(bits(p.kernelHeight).W))
  val kx = RegInit(0.U(bits(p.kernelWidth).W))
  val index = RegInit(0.U(bits(p.taps).W))
  val tap = RegInit(0.U(bits(p.taps).W))
  val group = RegInit(0.U(bits(groups).W))
  val position = RegInit(0.U(bits(p.outputHeight * p.outputWidth).W))
  // Producer coordinates address the next window; position/tap/group belong
  // exclusively to the consumer. A ready entry is immutable until consumed.
  val prepared = RegInit(VecInit(Seq.fill(2)(false.B)))
  val prepareEntry = RegInit(false.B)
  val replayEntry = RegInit(false.B)
  val cache = Module(new ConvWindowStorage(p, lanes, inputWidth, pipelineSnapshot, selection))
  cache.advance.foreach(_ := io.advance)
  val top = (oy * p.strideY.U).zext - p.padY.S
  val row = top + scan.zext
  val rowInside = row >= 0.S && row < p.height.S
  val present = VecInit((0 until p.kernelHeight).map(s => populated(s) && tags(s).zext === row))
  val evict = VecInit((0 until p.kernelHeight).map(s => !populated(s) || tags(s).zext < top || tags(s).zext >= top + p.kernelHeight.S))
  def nextRow(): Unit = {
    when(scan === (p.kernelHeight - 1).U) { scan := 0.U; state := snapshotRequest }
      .otherwise { scan := scan + 1.U; state := checkRows }
  }
  when(state === checkRows) {
    when(!rowInside || present.asUInt.orR) { nextRow() }
      .otherwise {
        assert(evict.asUInt.orR, "Missing row must have a reusable cache slot")
        slot := PriorityEncoder(evict.asUInt)
        loadChannel := 0.U; loadWord := 0.U; state := loadRow
      }
  }
  class Refill extends Bundle {
    val word = UInt(bits(p.inChannels * words).W)
    val mask = Vec(lanes, Bool())
    val last = Bool()
  }
  val metadata = Module(new Queue(new Refill, 4))
  val finalWord = loadWord === (words - 1).U
  val finalRead = finalWord && loadChannel === (p.inChannels - 1).U
  val column = loadWord * lanes.U
  io.read.valid := state === loadRow && metadata.io.enq.ready && !reset.asBool
  io.read.bits := 0.U.asTypeOf(io.read.bits)
  for (l <- 0 until lanes) {
    val enabled = column +& l.U < p.width.U
    io.read.bits.address(l) := loadChannel * stride.U + row.asUInt * p.width.U + column + l.U
    io.read.bits.enable(l) := enabled
    io.read.bits.laneValid(l) := enabled
    metadata.io.enq.bits.mask(l) := enabled
  }
  metadata.io.enq.valid := io.read.fire
  metadata.io.enq.bits.word := loadChannel * words.U + loadWord
  metadata.io.enq.bits.last := finalRead
  when(io.read.fire) {
    when(finalRead) { state := waitRow }
      .elsewhen(finalWord) { loadWord := 0.U; loadChannel := loadChannel + 1.U }
      .otherwise { loadWord := loadWord + 1.U }
  }
  io.response.ready := (state === loadRow || state === waitRow) && metadata.io.deq.valid && !reset.asBool
  metadata.io.deq.ready := io.response.fire
  cache.io.write := io.response.fire
  cache.io.writeSlot := slot
  cache.io.writeWord := metadata.io.deq.bits.word
  cache.io.writeMask := metadata.io.deq.bits.mask
  cache.io.writeData := io.response.bits.data
  when(io.response.fire) {
    assert(io.response.bits.laneValid.asUInt === metadata.io.deq.bits.mask.asUInt)
    when(metadata.io.deq.bits.last) {
      tags(slot) := row.asUInt; populated(slot) := true.B
      nextRow()
    }
  }
  val sy = top + ky.zext
  val sx = (ox * p.strideX.U).zext - p.padX.S + kx.zext
  val inside = sy >= 0.S && sy < p.height.S && sx >= 0.S && sx < p.width.S
  val matches = VecInit((0 until p.kernelHeight).map(s => populated(s) && tags(s).zext === sy))
  // The local SyncReadMem accepts every enabled read and returns it one
  // clock later. Padding follows the same metadata pipeline without a RAM read.
  // This protocol is independent of the variable-latency row-refill interface.
  val issueSnapshot = state === snapshotRequest && !reset.asBool
  val snapshotPending = RegNext(issueSnapshot, false.B)
  val responseIndex = RegEnable(index, issueSnapshot)
  val responseInside = RegEnable(inside, issueSnapshot)
  val responseEntry = RegEnable(prepareEntry, issueSnapshot)
  cache.io.read := issueSnapshot && inside
  cache.io.readSlot := PriorityEncoder(matches.asUInt)
  cache.io.readWord := ic * words.U + (sx.asUInt >> log2Ceil(lanes))
  cache.io.readBank := sx.asUInt.pad(bits(lanes))(bits(lanes) - 1, 0)
  cache.io.snapshotWrite := snapshotPending && !reset.asBool
  cache.io.snapshotEntry := responseEntry
  cache.io.replayEntry := replayEntry
  cache.io.snapshotIndex := responseIndex
  cache.io.snapshotData := Mux(responseInside, cache.io.readData, 0.S)
  cache.io.tap := tap
  // Publication follows the last local command, including all branch decodes.
  val commandDepth = config.MemoryPipelining.snapshotPlan(pipelineSnapshot, p.taps).depth
  val (snapshotCommit, commitIndex, commitEntry) = (0 until commandDepth)
    .foldLeft((snapshotPending, responseIndex, responseEntry)) {
      case ((valid, idx, entry), _) =>
        (RegNext(valid, false.B), RegEnable(idx, valid), RegEnable(entry, valid))
    }
  when(issueSnapshot) {
    when(inside) { assert(matches.asUInt.orR, "Window row must be loaded before snapshot") }
    when(index === (p.taps - 1).U) {
      index := 0.U; ic := 0.U; ky := 0.U; kx := 0.U
      state := snapshotDrain
    }.otherwise {
      index := index + 1.U
      when(kx === (p.kernelWidth - 1).U) {
        kx := 0.U
        when(ky === (p.kernelHeight - 1).U) { ky := 0.U; ic := ic + 1.U }
          .otherwise { ky := ky + 1.U }
      }.otherwise { kx := kx + 1.U }
    }
  }
  // Publish only after the final capture edge. There are no outstanding local
  // reads when the producer advances coordinates or starts refilling new rows.
  when(snapshotCommit && !reset.asBool && commitIndex === (p.taps - 1).U) {
    prepared(commitEntry) := true.B
    prepareEntry := !prepareEntry
    when(ox === (p.outputWidth - 1).U && oy === (p.outputHeight - 1).U) {
      state := done
    }.otherwise {
      when(ox === (p.outputWidth - 1).U) { ox := 0.U; oy := oy + 1.U }
        .otherwise { ox := ox + 1.U }
      // Skip the ownership wait only when the alternate entry was already
      // free before this edge. A release on this edge deliberately takes the
      // registered waitFree path; MAC acceptance never feeds cache addressing.
      state := Mux(!prepared(!prepareEntry),
        Mux(ox === (p.outputWidth - 1).U, checkRows, snapshotRequest), waitFree)
    }
  }
  // Registered ownership introduces no MAC-ready path into cache addressing.
  // The consumer can replay while this FSM checks/refills/snapshots the next
  // window. The original row scan and eviction policy are retained.
  when(state === waitFree && !prepared(prepareEntry)) {
    state := Mux(ox === 0.U, checkRows, snapshotRequest)
  }
  val issuing = prepared(replayEntry) && !reset.asBool
  val (selectedValid, selectedTap, selectedGroup, selectedPosition, pendingSelection) =
    selection.levels.dropRight(1).foldLeft((issuing, tap, group, position, false.B)) {
      case ((valid, idx, channel, pos, busy), _) =>
        val held = RegEnable(valid, false.B, io.advance)
        (held, RegEnable(idx, io.advance), RegEnable(channel, io.advance),
          RegEnable(pos, io.advance), busy || held)
    }
  io.valid := selectedValid && !reset.asBool
  io.operand := cache.io.operand
  io.tap := selectedTap; io.group := selectedGroup; io.position := selectedPosition
  io.drained := state === done && !prepared.asUInt.orR && !pendingSelection &&
    !snapshotPending && !snapshotCommit && !metadata.io.deq.valid
  when(issuing && io.advance) {
    when(tap === (p.taps - 1).U) {
      tap := 0.U
      when(group === (groups - 1).U) {
        group := 0.U
        prepared(replayEntry) := false.B
        replayEntry := !replayEntry
        when(position =/= (p.outputHeight * p.outputWidth - 1).U) {
          position := position + 1.U
        }
      }.otherwise { group := group + 1.U }
    }.otherwise { tap := tap + 1.U }
  }
  if (Verification.enabled) {
    when(issueSnapshot) { assert(!prepared(prepareEntry), "Snapshot producer must own a free entry") }
    when(cache.io.snapshotWrite) {
      assert(!prepared(responseEntry), "Snapshot capture cannot overwrite a ready entry")
      assert(!issuing || responseEntry =/= replayEntry, "Snapshot capture cannot overwrite replay")
    }
    when(snapshotCommit && commitIndex === (p.taps - 1).U && !reset.asBool) {
      assert(state === snapshotDrain)
    }
    assert(!(cache.io.read && cache.io.write), "Row refill and snapshot RAM reads remain exclusive")
  }
  when(io.start) {
    assert(state === idle, "Buffered Conv starts only after reset")
    ox := 0.U; oy := 0.U; scan := 0.U; state := checkRows
  }
  StreamChecks.assertStable(io.read)
}
