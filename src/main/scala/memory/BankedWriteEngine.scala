package memory

import chisel3._
import chisel3.util._
import config.{MemoryPipelining, Verification}
import interfaces.StreamPort

/** Queues write packets and retires each one when all of its enabled lanes commit to RAM. */
private[memory] class BankedWriteEngine(
    banking: ActivationBanking,
    parallelism: Int,
    dataWidth: Int,
    slots: Int,
    dualPortActivation: Boolean,
    pipelinePlan: MemoryPipelining.Plan
) extends Module {
  private val capacity = banking.capacity
  private val bankCount = banking.parallelism
  private val pointerWidth = math.max(1, log2Ceil(slots))
  private val slotCountWidth = math.max(1, log2Ceil(slots + 1))
  private val elementCountWidth = math.max(1, log2Ceil(capacity + 1))
  private val addressWidth = math.max(1, log2Ceil(capacity))

  private def next(index: UInt): UInt =
    if (slots == 1) 0.U(pointerWidth.W) else (index + 1.U)(pointerWidth - 1, 0)

  val io = IO(new Bundle {
    val write = Flipped(new StreamPort(new BankedWriteRequest(capacity, parallelism, dataWidth)))
    val running = Input(Bool())
    val active = Input(Bool())
    val begin = Input(Bool())
    val length = Input(UInt(elementCountWidth.W))
    val finish = Input(Bool())
    val writeEnable = Output(Vec(parallelism, Bool()))
    val address = Output(Vec(parallelism, UInt(addressWidth.W)))
    val data = Output(Vec(parallelism, SInt(dataWidth.W)))
    val count = Output(UInt(slotCountWidth.W))
    val finalQueued = Output(Bool())
    val writesDone = Output(Bool())
    val enqueued = Output(UInt(elementCountWidth.W))
    val committed = Output(UInt(elementCountWidth.W))
  })

  val running = io.running
  val active = io.active
  val length = RegInit(0.U(elementCountWidth.W))
  val enqueued = RegInit(0.U(elementCountWidth.W))
  val committed = RegInit(0.U(elementCountWidth.W))
  val finalQueued = RegInit(false.B)
  val writesDone = RegInit(false.B)

  val writeHead = RegInit(0.U(pointerWidth.W))
  val writeTail = RegInit(0.U(pointerWidth.W))
  val writeCount = RegInit(0.U(slotCountWidth.W))
  val writeUsed = RegInit(VecInit(Seq.fill(slots)(false.B)))
  val writes = Reg(Vec(slots, new BankedWriteRequest(capacity, parallelism, dataWidth)))
  val remaining = Reg(Vec(slots, Vec(parallelism, Bool())))
  val writeIssued = Wire(Vec(parallelism, Bool()))
  val selectedLaneOH = Wire(Vec(parallelism, Vec(parallelism, Bool())))
  val writeAddress = Wire(Vec(parallelism, UInt(math.max(1, log2Ceil(capacity)).W)))
  val writeData = Wire(Vec(parallelism, SInt(dataWidth.W)))
  val headWrite = writes(writeHead)
  val headRemaining = remaining(writeHead)
  val writeRetire = Wire(Bool())
  val registeredRetire = if (pipelinePlan.registerWriteCompletion) Some(Wire(Bool())) else None
  if (pipelinePlan.registerWriteCommand) {
    // RAM always accepts an enabled command. These registers consequently
    // advance every edge; reset/restart cancels validity before RAM enable.
    // Slot and lane identity travel with address/data, not with the live head.
    val commandValid = RegInit(VecInit(Seq.fill(parallelism)(false.B)))
    val commandSlot = Reg(UInt(pointerWidth.W))
    val commandLane = Reg(Vec(parallelism, UInt(math.max(1, log2Ceil(parallelism)).W)))
    val commandAddress = Reg(Vec(parallelism, UInt(math.max(1, log2Ceil(capacity)).W)))
    val commandData = Reg(Vec(parallelism, SInt(dataWidth.W)))
    // Look ahead only across an actual physical final commit. Queued packets
    // can sustain one command/port/cycle across a head change after fill.
    val selectionHead = Mux(writeRetire, next(writeHead), writeHead)
    val packet = writes(selectionHead)
    commandSlot := selectionHead
    for (bank <- 0 until parallelism) {
      writeIssued(bank) := running && commandValid(bank)
      selectedLaneOH(bank) := UIntToOH(commandLane(bank), parallelism).asBools
      writeAddress(bank) := commandAddress(bank)
      writeData(bank) := commandData(bank)
      Verification {
        when(writeIssued(bank)) {
          assert(active && writeUsed(commandSlot) && commandSlot === writeHead,
            "Write command lost head reservation or buffer ownership")
          assert(remaining(commandSlot)(commandLane(bank)), "Physical write committed twice")
          assert(banking.bank(commandAddress(bank)) === (if (dualPortActivation) bank / 2 else bank).U,
            "Write command changed physical bank")
          if (dualPortActivation) {
            assert((commandLane(bank) >= bankCount.U) === (bank % 2 == 1).B,
              "Write command changed physical port")
          }
        }
      }
    }
    if (pipelinePlan.registerWriteEligibility) {
      // Prepare only from registered unissued state. Consuming a group
      // invalidates its preparation; refill waits one edge for reservation
      // clears instead of excluding the current candidate combinationally.
      // Other slots prepare independently. Remaining still tracks physical
      // commits, so the refill bubble cannot retire or release a packet.
      val writePrepared = RegInit(VecInit(Seq.fill(slots)(false.B)))
      // Decode the destination once at admission. Each physical port owns
      // only its reachable lanes and clears its own lowest pending bit.
      val unissued = Reg(Vec(slots, Vec(parallelism, UInt(bankCount.W))))
      val consumed = Wire(Vec(parallelism, Vec(slots, Bool())))
      val lastBySlot = Wire(Vec(slots, Vec(parallelism, Bool())))
      val capture = Wire(Bool())
      // The unissued set stays immutable from launch through command
      // reservation. Invalidate all partial winners on consumption or reuse.
      for (s <- 0 until slots) {
        val clear = (io.write.fire && writeTail === s.U) ||
          VecInit((0 until parallelism).map(b => consumed(b)(s))).asUInt.orR
        val ready = PipelineNetwork.delay(writeUsed(s), pipelinePlan.writeRefillInterval - 2, clear)
        writePrepared(s) := ready && !clear
      }
      capture := running && active && writeUsed(selectionHead) && writePrepared(selectionHead)
      for (bank <- 0 until parallelism) {
        val firstLane = if (dualPortActivation) (bank % 2) * bankCount else 0
        val portLanes = firstLane until firstLane + bankCount
        val incoming = VecInit(portLanes.map { lane =>
          val address = io.write.bits.address(lane)
          io.write.bits.enable(lane) && address < capacity.U &&
            banking.matchesPort(address, lane, bank, dualPortActivation)
        }).asUInt
        val candidates = (0 until slots).map { slot =>
          val lanes = unissued(slot)(bank)
          val tree = pipelinePlan.writeEligibility
          val (valid, address, data, lane, last) = if (tree.depth == 1) {
            val decremented = lanes - 1.U
            val chosen = lanes & ~decremented
            (lanes.orR, Mux1H(chosen.asBools, portLanes.map(writes(slot).address(_))),
              Mux1H(chosen.asBools, portLanes.map(writes(slot).data(_))),
              OHToUInt(chosen).pad(log2Ceil(parallelism)) | firstLane.U, !(lanes & decremented).orR)
          } else {
            val best = PipelineNetwork.priority(tree, portLanes.map { l =>
              PipelineNetwork.Choice(lanes(l - firstLane),
                Cat(l.U(log2Ceil(parallelism).W), writes(slot).address(l), writes(slot).data(l)))
            })
            (best.valid, best.payload(dataWidth + addressWidth - 1, dataWidth),
              best.payload(dataWidth - 1, 0).asSInt, best.payload >> (dataWidth + addressWidth), !best.multiple)
          }
          val writeCandidateValid = RegNext(valid, false.B)
          val writeCandidateLane = RegNext(lane)
          val writeCandidateAddress = RegNext(address)
          val writeCandidateData = RegNext(data)
          val writeCandidateLast = if (pipelinePlan.registerWriteCompletion)
            Some(RegNext(last).suggestName("writeCandidateLast")) else None
          lastBySlot(slot)(bank) := !writeCandidateValid || writeCandidateLast.getOrElse(true.B)
          when(consumed(bank)(slot)) {
            unissued(slot)(bank) := lanes & (lanes - 1.U)
          }
          // Full-queue replacement wins over any earlier reservation update.
          when(io.write.fire && writeTail === slot.U) { unissued(slot)(bank) := incoming }
          Verification {
            when(writePrepared(slot) && writeCandidateValid && running) {
              assert(writeUsed(slot) && writePrepared(slot), "Write candidate lost slot ownership")
              val localLane = writeCandidateLane(banking.bankBits - 1, 0)
              assert(lanes(localLane) && remaining(slot)(writeCandidateLane),
                "Write candidate was already reserved or committed")
              writeCandidateLast.foreach { last =>
                assert(last === !(lanes & ~UIntToOH(localLane, bankCount)).orR,
                  "Write candidate completion metadata is stale")
              }
            }
          }
          (writeCandidateValid, writeCandidateAddress, writeCandidateData, writeCandidateLane)
        }
        val valid = capture && VecInit(candidates.map(_._1))(selectionHead)
        commandValid(bank) := valid
        when(valid) {
          commandAddress(bank) := VecInit(candidates.map(_._2))(selectionHead)
          commandData(bank) := VecInit(candidates.map(_._3))(selectionHead)
          commandLane(bank) := VecInit(candidates.map(_._4))(selectionHead)
        }
        for (s <- 0 until slots) { consumed(bank)(s) := valid && selectionHead === s.U }
      }
      if (pipelinePlan.registerWriteCompletion) {
        // This valid tag belongs to the same registered command group as
        // slot/address/data/lane. Each enabled RAM command always accepts on
        // its physical issue edge. Thus the tag retires only that actual
        // final write group, not the earlier candidate/command reservation.
        val commandFinal = RegInit(false.B)
        // Reduce independently of head arbitration. An eligible packet is
        // nonempty by admission, and its last group clears every port.
        val finalBySlot = VecInit((0 until slots).map { s =>
          VecInit(PipelineNetwork.partialAnd(pipelinePlan.writeCommand,
            lastBySlot(s).toSeq, io.write.fire && writeTail === s.U)).asUInt.andR
        })
        commandFinal := capture && finalBySlot(selectionHead)
        registeredRetire.get := running && commandFinal
        Verification {
          when(running && commandFinal) {
            assert(active && commandValid.asUInt.orR && writeUsed(commandSlot) && commandSlot === writeHead,
              "Final write tag without its physical command/head reservation")
          }
        }
      }
    } else for (bank <- 0 until parallelism) {
      val candidates = VecInit((0 until parallelism).map { lane =>
        val inFlight = commandValid(bank) && commandSlot === selectionHead && commandLane(bank) === lane.U
        remaining(selectionHead)(lane) && !inFlight && banking.matchesPort(packet.address(lane), lane, bank, dualPortActivation)
      })
      val selected = PriorityEncoderOH(candidates.asUInt)
      val valid = running && active && writeUsed(selectionHead) && candidates.asUInt.orR
      commandValid(bank) := valid
      when(valid) {
        commandLane(bank) := OHToUInt(selected)
        commandAddress(bank) := Mux1H(selected.asBools, packet.address)
        commandData(bank) := Mux1H(selected.asBools, packet.data)
      }
    }
  } else for (bank <- 0 until parallelism) {
    val candidates = VecInit((0 until parallelism).map { lane =>
      headRemaining(lane) && banking.matchesPort(headWrite.address(lane), lane, bank, dualPortActivation)
    })
    writeIssued(bank) := running && active && writeUsed(writeHead) && candidates.asUInt.orR
    // Keep the lowest-lane grant one-hot through selection and commit.
    // Encoding then dynamically indexing the packet adds a decode/mux cone
    // to every bank; neither data selection nor a binary lane is needed by ready.
    selectedLaneOH(bank) := PriorityEncoderOH(candidates.asUInt).asBools
    writeAddress(bank) := Mux1H(selectedLaneOH(bank), headWrite.address)
    writeData(bank) := Mux1H(selectedLaneOH(bank), headWrite.data)
  }
  val written = VecInit((0 until parallelism).map { lane =>
    (0 until parallelism).map(b => writeIssued(b) && selectedLaneOH(b)(lane)).reduce(_ || _)
  })
  // Every remaining lane commits this cycle iff their banks are distinct.
  // Evaluate that per slot before head selection, keeping queue availability
  // independent of lane priority, payload muxes and the physical grant cone.
  val lastWrite = VecInit((0 until slots).map { slot =>
    val conflicts = for (lane <- 0 until parallelism; other <- 0 until lane) yield {
      remaining(slot)(lane) && remaining(slot)(other) &&
        banking.bank(writes(slot).address(lane)) === banking.bank(writes(slot).address(other)) &&
        (if (dualPortActivation) (lane / bankCount == other / bankCount).B else true.B)
    }
    !conflicts.foldLeft(false.B)(_ || _)
  })
  writeRetire := (if (pipelinePlan.registerWriteCompletion) registeredRetire.get
  else if (pipelinePlan.registerWriteCommand) {
    running && writeUsed(writeHead) && (headRemaining.asUInt & ~written.asUInt) === 0.U
  } else running && writeUsed(writeHead) &&
    (!headRemaining.asUInt.orR || (active && lastWrite(writeHead))))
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

  when(io.begin) {
    length := io.length
    enqueued := 0.U
    committed := 0.U
    finalQueued := false.B
    writesDone := false.B
  }
  io.writeEnable := writeIssued
  io.address := writeAddress
  io.data := writeData
  io.count := writeCount
  io.finalQueued := finalQueued
  io.writesDone := writesDone
  io.enqueued := enqueued
  io.committed := committed

  when(io.finish) {
    assert(committed === length && enqueued === length, "Completion before all physical writes")
  }

  // Verification-only history catches duplicates across transactions.
  Verification {
    assert(writeRetire === (running && writeUsed(writeHead) &&
      (headRemaining.asUInt & ~written.asUInt) === 0.U), "Write retirement must match physical commits")
    assert(writeCount === PopCount(writeUsed), "Write queue accounting mismatch")
    assert(committed <= enqueued && enqueued <= length, "Write commit accounting mismatch")
    when(io.write.fire) {
      assert(!writeUsed(writeTail) || (writeRetire && writeHead === writeTail),
        "Overwriting a queued write")
    }
    val seen = RegInit(0.U(capacity.W))
    when(io.begin) { seen := 0.U }
    when(io.write.fire) {
      val mask = (0 until parallelism).map { lane =>
        Mux(io.write.bits.enable(lane), UIntToOH(io.write.bits.address(lane), capacity), 0.U(capacity.W))
      }.reduce(_ | _)
      assert((seen & mask) === 0.U, "Destination written twice in tensor fill")
      seen := seen | mask
    }
  }
}
