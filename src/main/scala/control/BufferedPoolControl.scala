package control

import chisel3._
import chisel3.util._
import interfaces._
import memory._
import TraversalMath.counterWidth

object BufferedPoolControl {
  def supports(pool: PoolWindow): Boolean =
    pool.kernel == Seq(2, 2) && pool.strides == Seq(2, 2) && pool.pads.forall(_ == 0)
}

/** Refill two rows of a nonoverlapping 2x2 window group using consecutive
  * activation addresses. Two local entries allow refill to overlap replay.
  */
class BufferedPoolControl(pool: PoolWindow, lanes: Int, capacity: Int, width: Int,
                          storage: StorageLayout) extends Module {
  require(lanes >= 2 && isPow2(lanes) && BufferedPoolControl.supports(pool))
  private val laneBits = log2Ceil(lanes)
  private val inputWidth = pool.shape(2)
  private val channelStride = storage.channelStride(pool.shape).getOrElse(pool.shape.tail.product)
  private val groups = (pool.outputWidth - 1) / lanes + 1
  private val tail = (pool.outputWidth - 1) % lanes + 1
  private val outputBits = counterWidth(pool.outputs)
  val io = IO(new Bundle {
    val start = Input(Bool())
    val read = new StreamPort(new BankedReadRequest(capacity, lanes, width, 8))
    val response = Flipped(new StreamPort(new BankedReadResponse(lanes, width, 8)))
    val operands = Vec(lanes, new StreamPort(new TraversalBeat(1, width)))
    val busy = Output(Bool())
  })

  val started = RegInit(false.B)
  val filled = RegInit(false.B)
  val prepare = RegInit(false.B)
  val replay = RegInit(false.B)
  val reserved = RegInit(VecInit(Seq.fill(2)(false.B)))
  val valid = RegInit(VecInit(Seq.fill(2)(false.B)))
  val firstLane = Reg(Vec(2, UInt(laneBits.W)))
  val active = Reg(Vec(2, Vec(lanes, Bool())))
  val last = Reg(Vec(2, Vec(lanes, Bool())))
  val samples = Reg(Vec(2, Vec(lanes, Vec(4, SInt(pool.bitWidth.W)))))
  val running = !reset.asBool
  when(io.start) { started := true.B }

  val group = RegInit(0.U(counterWidth(groups).W))
  val outputRow = RegInit(0.U(counterWidth(pool.outputHeight).W))
  val channel = RegInit(0.U(counterWidth(pool.channels).W))
  val channelBase = RegInit(0.U(counterWidth(capacity).W))
  val rowBase = RegInit(0.U(counterWidth(capacity).W))
  val output = RegInit(0.U(outputBits.W))
  val lastGroup = group === (groups - 1).U
  val size = Mux(lastGroup, tail.U, lanes.U)
  val twoWords = size > (lanes / 2).U
  // Word 0/1 refills the left/right part of the top row, word 2/3 the bottom.
  val word = RegInit(0.U(2.W))
  val finalWord = Mux(twoWords, 3.U, 2.U)

  io.read.valid := running && started && !filled && (word =/= 0.U || !reserved(prepare))
  val column = (group << (laneBits + 1)) + Mux(word(0), lanes.U, 0.U)
  val row = rowBase + Mux(word(1), inputWidth.U, 0.U)
  for (lane <- 0 until lanes) {
    val enabled = Mux(word(0), (lanes + lane).U, lane.U) < (size << 1)
    io.read.bits.address(lane) := row + column + lane.U
    io.read.bits.enable(lane) := enabled
    io.read.bits.laneValid(lane) := enabled
    io.read.bits.padding(lane) := 0.S
  }
  // Carry the refill entry and its final-word marker through the fabric.
  // Requests for the next group can issue before this group's data returns.
  io.read.bits.tag := Cat(word === finalWord, prepare, word)
  when(io.read.fire && word === 0.U) {
    reserved(prepare) := true.B
    firstLane(prepare) := output.pad(laneBits)(laneBits - 1, 0)
    for (lane <- 0 until lanes) {
      val relative = (lane.U(laneBits.W) - output.pad(laneBits))(laneBits - 1, 0)
      active(prepare)(lane) := relative < size
      last(prepare)(lane) := output +& relative +& lanes.U >= pool.outputs.U
    }
  }
  when(io.read.fire && word =/= finalWord) { word := word + Mux(twoWords, 1.U, 2.U) }
  when(io.read.fire && word === finalWord) {
    prepare := !prepare
    word := 0.U
    output := output + size
    when(!lastGroup) { group := group + 1.U }
      .otherwise {
        group := 0.U
        when(outputRow =/= (pool.outputHeight - 1).U) {
          outputRow := outputRow + 1.U
          rowBase := rowBase + (2 * inputWidth).U
        }.elsewhen(channel =/= (pool.channels - 1).U) {
          val nextBase = channelBase + channelStride.U
          outputRow := 0.U
          channel := channel + 1.U
          channelBase := nextBase
          rowBase := nextBase
        }.otherwise { filled := true.B }
      }
  }

  io.response.ready := running && started
  val returnedWord = io.response.bits.tag(1, 0)
  val returnedEntry = io.response.bits.tag(2)
  when(io.response.fire) {
    assert(reserved(returnedEntry) && !valid(returnedEntry), "Pool refill must own its destination")
    for (lane <- 0 until lanes) {
      // Rotate each input pair once at capture. Replay uses only the four
      // samples already assigned to its lane, even when a row starts mid-group.
      val relative = lane.U(laneBits.W) - firstLane(returnedEntry)
      val column = (relative << 1)(laneBits - 1, 0)
      when(active(returnedEntry)(lane) && returnedWord(0) === relative(laneBits - 1)) {
        assert(io.response.bits.laneValid(column) && io.response.bits.laneValid(column | 1.U),
          "Pool refill must return both samples of an enabled window")
        samples(returnedEntry)(lane)(Cat(returnedWord(1), 0.U(1.W))) := io.response.bits.data(column)
        samples(returnedEntry)(lane)(Cat(returnedWord(1), 1.U(1.W))) := io.response.bits.data(column | 1.U)
      }
    }
    when(io.response.bits.tag(3)) { valid(returnedEntry) := true.B }
  }

  val tap = RegInit(0.U(2.W))
  val accepted = RegInit(VecInit(Seq.fill(lanes)(false.B)))
  val replaying = running && valid(replay)
  val done = Wire(Vec(lanes, Bool()))
  for (lane <- 0 until lanes) {
    val enabled = active(replay)(lane)
    val out = io.operands(lane)
    out.valid := replaying && enabled && !accepted(lane)
    out.bits.data(0) := samples(replay)(lane)(tap)
    out.bits.laneValid(0) := enabled
    out.bits.first := tap === 0.U
    out.bits.endGroup := tap === 3.U
    out.bits.last := out.bits.endGroup && last(replay)(lane)
    done(lane) := !enabled || accepted(lane) || out.fire
    when(out.fire) { accepted(lane) := true.B }
    StreamChecks.assertStable(out)
  }
  when(replaying && done.asUInt.andR) {
    accepted.foreach(_ := false.B)
    tap := tap + 1.U
    when(tap === 3.U) {
      reserved(replay) := false.B
      valid(replay) := false.B
      replay := !replay
    }
  }
  io.busy := started && (!filled || reserved.asUInt.orR)
  StreamChecks.assertStable(io.read)
}
