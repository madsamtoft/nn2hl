package memory

import chisel3._
import chisel3.util._
import config.Verification
import interfaces.StreamChecks

/** Standalone ping-pong fabric. ModelExecutor deliberately retains MemoryHandler.
  * Each accepted read reserves a result slot through response consumption.
  * Banks choose the oldest requesting slot independently; only delivery is FIFO.
  */
class BankedActivationMemory(capacity: Int, parallelism: Int, dataWidth: Int,
                             queueDepth: Int = 0, tagWidth: Int = 8) extends Module {
  require(parallelism > 0 && isPow2(parallelism))
  require(dataWidth > 0 && tagWidth > 0)
  val banking = ActivationBanking(capacity, parallelism)
  val slots: Int = if (queueDepth == 0) math.max(4, 2 * parallelism) else queueDepth
  require(slots > 0 && isPow2(slots), "Transaction slots must be a positive power of two")
  private val pointerWidth = math.max(1, log2Ceil(slots))
  private val slotCountWidth = math.max(1, log2Ceil(slots + 1))
  private val elementCountWidth = math.max(1, log2Ceil(capacity + 1))
  val io = IO(new BankedActivationIO(capacity, parallelism, dataWidth, tagWidth))
  val banks = withReset(reset.asBool || io.restart) {
    Seq.tabulate(2, parallelism) { (buffer, bank) =>
      val memory = Module(new ActivationBank(banking.depths(bank), dataWidth))
      memory.suggestName(s"memory${if (buffer == 0) "A" else "B"}_bank_$bank")
      memory
    }
  }
  val traffic = if (Verification.enabled) Some(IO(Output(new Bundle {
    val reads = UInt(log2Ceil(parallelism + 1).W)
    val writes = UInt(log2Ceil(parallelism + 1).W)
  }))) else None
  traffic.foreach { t =>
    t.reads := PopCount(VecInit(banks.flatten.map(_.io.readEnable)))
    t.writes := PopCount(VecInit(banks.flatten.map(_.io.writeEnable)))
  }
  private def next(index: UInt): UInt =
    if (slots == 1) 0.U(pointerWidth.W) else (index + 1.U)(pointerWidth - 1, 0)

  withReset(reset.asBool || io.restart) {
    val running = !reset.asBool && !io.restart
    val sourceIsB = RegInit(false.B)
    val sourceFull = RegInit(false.B)
    val active = RegInit(false.B)
    val loading = RegInit(false.B)
    val length = RegInit(0.U(elementCountWidth.W))
    val enqueued = RegInit(0.U(elementCountWidth.W))
    val committed = RegInit(0.U(elementCountWidth.W))
    val finalQueued = RegInit(false.B)
    val writesDone = RegInit(false.B)
    val completed = RegInit(false.B)
    completed := false.B
    io.sourceIsB := sourceIsB
    io.sourceFull := sourceFull
    io.writeActive := active
    io.enqueued := enqueued
    io.committed := committed
    io.completed := completed && running

    val readHead = RegInit(0.U(pointerWidth.W))
    val readTail = RegInit(0.U(pointerWidth.W))
    val readCount = RegInit(0.U(slotCountWidth.W))
    val readUsed = RegInit(VecInit(Seq.fill(slots)(false.B)))
    val requests = Reg(Vec(slots, new BankedReadRequest(capacity, parallelism, dataWidth, tagWidth)))
    val needed = RegInit(VecInit(Seq.fill(slots)(VecInit(Seq.fill(parallelism)(false.B)))))
    val arrived = RegInit(VecInit(Seq.fill(slots)(VecInit(Seq.fill(parallelism)(false.B)))))
    val results = Reg(Vec(slots, Vec(parallelism, SInt(dataWidth.W))))
    io.readBusy := readCount =/= 0.U
    io.response.valid := running && readUsed(readHead) && arrived(readHead).asUInt.andR
    io.response.bits.data := results(readHead)
    io.response.bits.laneValid := requests(readHead).laneValid
    io.response.bits.tag := requests(readHead).tag
    io.read.ready := running && sourceFull && (!active || (!loading && !finalQueued)) &&
      (readCount < slots.U || io.response.fire)

    val readGrant = Wire(Vec(parallelism, Bool()))
    val grantSlots = Wire(Vec(parallelism, Vec(slots, Bool())))
    val slotMasks = Wire(Vec(parallelism, Vec(slots, Vec(parallelism, Bool()))))
    val grantMask = Wire(Vec(parallelism, Vec(parallelism, Bool())))
    val grantAddress = Wire(Vec(parallelism, UInt(math.max(1, log2Ceil(capacity)).W)))
    val pending = Wire(Vec(parallelism, Bool()))
    val pendingSlot = Wire(Vec(parallelism, UInt(pointerWidth.W)))
    val pendingMask = Wire(Vec(parallelism, Vec(parallelism, Bool())))
    val responseData = Wire(Vec(parallelism, SInt(dataWidth.W)))

    for (bank <- 0 until parallelism) {
      // Static slot/lane selection avoids rotating dynamic Vec reads followed
      // by binary selection and another decode. Compute each slot's lowest
      // lane and duplicate mask in parallel, then select the oldest slot with
      // circular one-hot priority. Arbitration order and registers are unchanged.
      val local = (0 until slots).map { slot =>
        val lanes = VecInit((0 until parallelism).map { lane =>
          readUsed(slot) && needed(slot)(lane) && banking.bank(requests(slot).address(lane)) === bank.U
        })
        val chosen = PriorityEncoderOH(lanes.asUInt)
        val address = Mux1H((0 until parallelism).map(l => chosen(l) -> requests(slot).address(l)))
        for (l <- 0 until parallelism) {
          slotMasks(bank)(slot)(l) := lanes(l) && requests(slot).address(l) === address
        }
        (lanes.asUInt.orR, address)
      }
      val candidates = VecInit(local.map(_._1)).asUInt
      val afterHead = VecInit(local.zipWithIndex.map { case ((valid, _), slot) => valid && slot.U >= readHead }).asUInt
      val selected = Mux(afterHead.orR, PriorityEncoderOH(afterHead), PriorityEncoderOH(candidates))
      grantSlots(bank) := selected.asBools
      grantAddress(bank) := Mux1H((0 until slots).map(s => selected(s) -> local(s)._2))
      grantMask(bank) := Mux1H((0 until slots).map(s => selected(s) -> slotMasks(bank)(s)))
      readGrant(bank) := running && candidates.orR
      when(readGrant(bank)) { assert(PopCount(selected) === 1.U, "Read grant must select one reserved slot") }
      pending(bank) := RegNext(readGrant(bank), false.B)
      pendingSlot(bank) := RegEnable(OHToUInt(selected).pad(pointerWidth), readGrant(bank))
      pendingMask(bank) := RegEnable(grantMask(bank), readGrant(bank))
      val bufferB = RegEnable(sourceIsB, readGrant(bank))
      responseData(bank) := Mux(bufferB, banks(1)(bank).io.readData, banks(0)(bank).io.readData)
      when(pending(bank)) {
        assert(readUsed(pendingSlot(bank)), "RAM response without reserved transaction")
        assert(Mux(bufferB, banks(1)(bank).io.readValid, banks(0)(bank).io.readValid),
          "Physical bank must respond one cycle after issue")
      }
    }

    for (slot <- 0 until slots; lane <- 0 until parallelism) {
      val issued = (0 until parallelism).map { b =>
        readGrant(b) && grantSlots(b)(slot) && slotMasks(b)(slot)(lane)
      }.reduce(_ || _)
      val returned = (0 until parallelism).map { b =>
        pending(b) && pendingSlot(b) === slot.U && pendingMask(b)(lane)
      }
      when(issued) { needed(slot)(lane) := false.B }
      when(returned.reduce(_ || _)) {
        assert(!arrived(slot)(lane), "Duplicate RAM response")
        results(slot)(lane) := Mux1H(returned, responseData)
        arrived(slot)(lane) := true.B
      }
    }
    when(io.response.fire) {
      readUsed(readHead) := false.B
      readHead := next(readHead)
    }
    when(io.read.fire) {
      requests(readTail) := io.read.bits
      readUsed(readTail) := true.B
      for (lane <- 0 until parallelism) {
        val enabled = io.read.bits.enable(lane) && io.read.bits.laneValid(lane)
        assert(!io.read.bits.enable(lane) || io.read.bits.laneValid(lane), "Inactive lane cannot enable RAM")
        when(enabled) { assert(io.read.bits.address(lane) < capacity.U, "Read address exceeds capacity") }
        needed(readTail)(lane) := enabled && io.read.bits.address(lane) < capacity.U
        arrived(readTail)(lane) := !enabled
        results(readTail)(lane) := Mux(io.read.bits.laneValid(lane), io.read.bits.padding(lane), 0.S)
      }
      readTail := next(readTail)
    }
    when(io.read.fire =/= io.response.fire) {
      readCount := Mux(io.read.fire, readCount + 1.U, readCount - 1.U)
    }

    val writeHead = RegInit(0.U(pointerWidth.W))
    val writeTail = RegInit(0.U(pointerWidth.W))
    val writeCount = RegInit(0.U(slotCountWidth.W))
    val writeUsed = RegInit(VecInit(Seq.fill(slots)(false.B)))
    val writes = Reg(Vec(slots, new BankedWriteRequest(capacity, parallelism, dataWidth)))
    val remaining = RegInit(VecInit(Seq.fill(slots)(VecInit(Seq.fill(parallelism)(false.B)))))
    val writeGrant = Wire(Vec(parallelism, Bool()))
    val writeLane = Wire(Vec(parallelism, UInt(math.max(1, log2Ceil(parallelism)).W)))
    for (bank <- 0 until parallelism) {
      val candidates = VecInit((0 until parallelism).map { lane =>
        remaining(writeHead)(lane) && banking.bank(writes(writeHead).address(lane)) === bank.U
      })
      writeGrant(bank) := running && active && writeUsed(writeHead) && candidates.asUInt.orR
      writeLane(bank) := (if (parallelism == 1) 0.U(1.W) else PriorityEncoder(candidates.asUInt))
    }
    val written = VecInit((0 until parallelism).map { lane =>
      (0 until parallelism).map(b => writeGrant(b) && writeLane(b) === lane.U).reduce(_ || _)
    })
    val writeRetire = running && writeUsed(writeHead) &&
      (remaining(writeHead).asUInt & ~written.asUInt) === 0.U
    io.write.ready := running && active && !finalQueued && (writeCount < slots.U || writeRetire)
    when(written.asUInt.orR) { committed := committed + PopCount(written) }
    for (lane <- 0 until parallelism) {
      when(written(lane)) { remaining(writeHead)(lane) := false.B }
    }
    when(writeRetire) {
      writeUsed(writeHead) := false.B
      writeHead := next(writeHead)
      when(writes(writeHead).last) { writesDone := true.B }
    }
    when(io.write.fire) {
      val nextEnqueued = enqueued +& PopCount(io.write.bits.enable)
      assert(io.write.bits.enable.asUInt.orR, "Write transaction must contain a value")
      assert(nextEnqueued <= length, "Too many tensor writes")
      assert(io.write.bits.last === (nextEnqueued === length), "Last must mark configured tensor end")
      for (lane <- 0 until parallelism) {
        when(io.write.bits.enable(lane)) {
          assert(io.write.bits.address(lane) < capacity.U, "Write address exceeds capacity")
        }
        for (other <- 0 until lane) {
          assert(!(io.write.bits.enable(lane) && io.write.bits.enable(other) &&
            io.write.bits.address(lane) === io.write.bits.address(other)), "Duplicate enabled write address")
        }
        remaining(writeTail)(lane) := io.write.bits.enable(lane) && io.write.bits.address(lane) < capacity.U
      }
      writes(writeTail) := io.write.bits
      writeUsed(writeTail) := true.B
      writeTail := next(writeTail)
      enqueued := nextEnqueued
      when(io.write.bits.last) { finalQueued := true.B }
    }
    when(io.write.fire =/= writeRetire) {
      writeCount := Mux(io.write.fire, writeCount + 1.U, writeCount - 1.U)
    }

    for (buffer <- 0 until 2; bank <- 0 until parallelism) {
      val memory = banks(buffer)(bank)
      val isSource = sourceIsB === (buffer == 1).B
      val isDestination = Mux(loading, (buffer == 0).B, !isSource)
      memory.io.readEnable := readGrant(bank) && isSource
      memory.io.readRow := banking.row(grantAddress(bank))
      memory.io.writeEnable := writeGrant(bank) && isDestination
      memory.io.writeRow := banking.row(writes(writeHead).address(writeLane(bank)))
      memory.io.writeData := writes(writeHead).data(writeLane(bank))
    }

    io.configure.ready := running && !active && readCount === 0.U && writeCount === 0.U &&
      Mux(io.configure.bits.load, !sourceFull, sourceFull)
    when(io.configure.fire) {
      assert(io.configure.bits.length > 0.U && io.configure.bits.length <= capacity.U,
        "Tensor length exceeds capacity")
      active := true.B
      loading := io.configure.bits.load
      length := io.configure.bits.length
      enqueued := 0.U
      committed := 0.U
      finalQueued := false.B
      writesDone := false.B
    }
    when(running && active && writesDone && writeCount === 0.U && readCount === 0.U) {
      assert(committed === length && enqueued === length, "Completion before all physical writes")
      active := false.B
      completed := true.B
      sourceFull := true.B
      sourceIsB := Mux(loading, false.B, !sourceIsB)
    }

    // Verification-only history catches duplicates across transactions as well
    // as within one beat, without adding a capacity-sized bitmap to FPGA RTL.
    Verification {
      assert(readCount === PopCount(readUsed), "Read reservation accounting mismatch")
      assert(writeCount === PopCount(writeUsed), "Write queue accounting mismatch")
      assert(committed <= enqueued && enqueued <= length, "Write commit accounting mismatch")
      when(io.read.fire) {
        assert(!readUsed(readTail) || (io.response.fire && readHead === readTail), "Overwriting a read reservation")
      }
      when(io.write.fire) {
        assert(!writeUsed(writeTail) || (writeRetire && writeHead === writeTail), "Overwriting a queued write")
      }
      val seen = RegInit(0.U(capacity.W))
      when(io.configure.fire) { seen := 0.U }
      when(io.write.fire) {
        val mask = (0 until parallelism).map { lane =>
          Mux(io.write.bits.enable(lane), UIntToOH(io.write.bits.address(lane), capacity), 0.U(capacity.W))
        }.reduce(_ | _)
        assert((seen & mask) === 0.U, "Destination written twice in tensor fill")
        seen := seen | mask
      }
    }
    StreamChecks.assertStable(io.response, io.restart)
  }
}
