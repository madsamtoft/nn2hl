package control

import chisel3._
import chisel3.util._
import interfaces._
import memory._

/** Stream cached taps through a reserved synchronous-read pipeline. A separate
  * refill engine loads missing rows and prefetches into a spare row slot while
  * computation proceeds. Traversal advances on read issue; broadcast metadata
  * advances only when every active recipient has accepted the queued operand.
  */
class BufferedConvControl(p: Window, lanes: Int, capacity: Int, width: Int,
                          storage: StorageLayout, inputWidth: Int) extends Module {
  require(lanes >= 2 && isPow2(lanes))
  require(inputWidth > 0 && inputWidth <= width)
  private def bits(n: Int): Int = math.max(1, log2Ceil(n max 1))
  private val words = (p.width + lanes - 1) / lanes
  private val groups = (p.outChannels + lanes - 1) / lanes
  private val slots = p.kernelSize + 1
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
  val active = RegInit(false.B)
  val started = RegInit(false.B)
  val issuedAll = RegInit(false.B)
  val ox = RegInit(0.U(bits(p.outputWidth).W))
  val oy = RegInit(0.U(bits(p.outputHeight).W))
  val ic = RegInit(0.U(bits(p.inChannels).W))
  val ky = RegInit(0.U(bits(p.kernelSize).W))
  val kx = RegInit(0.U(bits(p.kernelSize).W))
  val tap = RegInit(0.U(bits(p.taps).W))
  val group = RegInit(0.U(bits(groups).W))
  val position = RegInit(0.U(bits(p.outputHeight * p.outputWidth).W))
  val tags = Reg(Vec(slots, UInt(bits(p.height).W)))
  val populated = RegInit(VecInit(Seq.fill(slots)(false.B)))
  val cache = Module(new ConvWindowStorage(p, lanes, inputWidth))
  val top = (oy * p.stride.U).zext - p.padding.S
  def missingRows(base: SInt): Seq[Bool] = (0 until p.kernelSize).map { k =>
    val row = base + k.S
    row >= 0.S && row < p.height.S &&
      !VecInit((0 until slots).map(s => populated(s) && tags(s).zext === row)).asUInt.orR
  }
  val missing = VecInit(missingRows(top))
  val nextTop = top + p.stride.S
  val nextMissing = VecInit(missingRows(nextTop))
  val evict = VecInit((0 until slots).map(s =>
    !populated(s) || tags(s).zext < top || tags(s).zext >= top + p.kernelSize.S))
  val needCurrent = missing.asUInt.orR
  val prefetch = oy =/= (p.outputHeight - 1).U && nextMissing.asUInt.orR
  val selectedRow = Mux(needCurrent, top + PriorityEncoder(missing.asUInt).zext,
    nextTop + PriorityEncoder(nextMissing.asUInt).zext)

  // Only the refill engine owns these registers. A slot stays unavailable until
  // the final response commits all channels of its tagged row to window RAM.
  val refillIdle :: loadRow :: waitRow :: Nil = Enum(3)
  val refill = RegInit(refillIdle)
  val loadSlot = RegInit(0.U(bits(slots).W))
  val loadRowTag = RegInit(0.U(bits(p.height).W))
  val loadChannel = RegInit(0.U(bits(p.inChannels).W))
  val loadWord = RegInit(0.U(bits(words).W))
  when(active && refill === refillIdle && (needCurrent || prefetch) && evict.asUInt.orR) {
    val chosen = PriorityEncoder(evict.asUInt)
    loadSlot := chosen
    loadRowTag := selectedRow.asUInt
    populated(chosen) := false.B
    loadChannel := 0.U
    loadWord := 0.U
    refill := loadRow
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
  io.read.valid := refill === loadRow && metadata.io.enq.ready && !reset.asBool
  io.read.bits := 0.U.asTypeOf(io.read.bits)
  for (l <- 0 until lanes) {
    val enabled = column +& l.U < p.width.U
    io.read.bits.address(l) := loadChannel * stride.U + loadRowTag * p.width.U + column + l.U
    io.read.bits.enable(l) := enabled
    io.read.bits.laneValid(l) := enabled
    metadata.io.enq.bits.mask(l) := enabled
  }
  metadata.io.enq.valid := io.read.fire
  metadata.io.enq.bits.word := loadChannel * words.U + loadWord
  metadata.io.enq.bits.last := finalRead
  when(io.read.fire) {
    when(finalRead) { refill := waitRow }
      .elsewhen(finalWord) { loadWord := 0.U; loadChannel := loadChannel + 1.U }
      .otherwise { loadWord := loadWord + 1.U }
  }
  io.response.ready := refill =/= refillIdle && metadata.io.deq.valid && !reset.asBool
  metadata.io.deq.ready := io.response.fire
  cache.io.write := io.response.fire
  cache.io.writeSlot := loadSlot
  cache.io.writeWord := metadata.io.deq.bits.word
  cache.io.writeMask := metadata.io.deq.bits.mask
  cache.io.writeData := io.response.bits.data
  when(io.response.fire) {
    assert(io.response.bits.laneValid.asUInt === metadata.io.deq.bits.mask.asUInt)
    when(metadata.io.deq.bits.last) {
      tags(loadSlot) := loadRowTag
      populated(loadSlot) := true.B
      refill := refillIdle
    }
  }

  class Operand extends Bundle {
    val data = SInt(inputWidth.W)
    val tap = UInt(bits(p.taps).W)
    val group = UInt(bits(groups).W)
    val position = UInt(bits(p.outputHeight * p.outputWidth).W)
  }
  private val operandDepth = 4
  val operands = Module(new Queue(new Operand, operandDepth))
  operands.io.deq.ready := io.advance && !reset.asBool
  io.valid := operands.io.deq.valid && !reset.asBool
  io.operand := operands.io.deq.bits.data
  io.tap := operands.io.deq.bits.tap
  io.group := operands.io.deq.bits.group
  io.position := operands.io.deq.bits.position
  val consume = operands.io.deq.fire
  // Reserve space before a synchronous read, including its in-flight response.
  // A full queue may resume immediately when its head is accepted.
  val reserved = RegInit(0.U(bits(operandDepth + 1).W))
  val issue = active && !needCurrent && (reserved < operandDepth.U || consume) && !reset.asBool
  when(issue =/= consume) { reserved := Mux(issue, reserved + 1.U, reserved - 1.U) }
  val pending = RegNext(issue, false.B)
  val request = Reg(new Operand)
  val padding = RegInit(false.B)
  val sy = top + ky.zext
  val sx = (ox * p.stride.U).zext - p.padding.S + kx.zext
  val inside = sy >= 0.S && sy < p.height.S && sx >= 0.S && sx < p.width.S
  val matches = VecInit((0 until slots).map(s => populated(s) && tags(s).zext === sy))
  cache.io.read := issue && inside
  cache.io.readSlot := PriorityEncoder(matches.asUInt)
  cache.io.readWord := ic * words.U + (sx.asUInt >> log2Ceil(lanes))
  cache.io.readBank := sx.asUInt.pad(bits(lanes))(bits(lanes) - 1, 0)
  when(issue) {
    when(inside) { assert(matches.asUInt.orR, "Window row must be loaded before reading a tap") }
    request.data := 0.S
    request.tap := tap
    request.group := group
    request.position := position
    padding := !inside
  }
  operands.io.enq.valid := pending && !reset.asBool
  operands.io.enq.bits := request
  operands.io.enq.bits.data := Mux(padding, 0.S, cache.io.readData)
  when(pending && !reset.asBool) {
    assert(operands.io.enq.ready, "Reserved window read response must have storage")
  }
  assert(reserved <= operandDepth.U)
  assert(reserved === operands.io.count +& pending.asUInt, "Operand reservations must include in-flight reads")

  when(issue) {
    when(tap === (p.taps - 1).U) {
      tap := 0.U; ic := 0.U; ky := 0.U; kx := 0.U
      when(group === (groups - 1).U) {
        group := 0.U
        when(position === (p.outputHeight * p.outputWidth - 1).U) {
          active := false.B; issuedAll := true.B
        }.otherwise {
          position := position + 1.U
          when(ox === (p.outputWidth - 1).U) { ox := 0.U; oy := oy + 1.U }
            .otherwise { ox := ox + 1.U }
        }
      }.otherwise { group := group + 1.U }
    }.otherwise {
      tap := tap + 1.U
      when(kx === (p.kernelSize - 1).U) {
        kx := 0.U
        when(ky === (p.kernelSize - 1).U) { ky := 0.U; ic := ic + 1.U }
          .otherwise { ky := ky + 1.U }
      }.otherwise { kx := kx + 1.U }
    }
  }
  when(io.start) {
    assert(!started, "Buffered Conv starts only after reset")
    started := true.B
    active := true.B
  }
  io.drained := issuedAll && reserved === 0.U && !pending && refill === refillIdle && !metadata.io.deq.valid
  StreamChecks.assertStable(io.read)
}
