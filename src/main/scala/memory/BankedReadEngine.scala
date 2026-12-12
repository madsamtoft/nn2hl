package memory

import chisel3._
import chisel3.util._
import config.{MemoryPipelining, Verification}
import interfaces.StreamPort

/** Reserves one slot per read request packet and assembles per-port RAM returns.
  * The slot stays reserved until the response packet is accepted.
  */
private[memory] class BankedReadEngine(
                                        banking: ActivationBanking,
                                        parallelism: Int,
                                        dataWidth: Int,
                                        slots: Int,
                                        tagWidth: Int,
                                        dualPortActivation: Boolean,
                                        pipelinePlan: MemoryPipelining.Plan,
    singleBuffer: Boolean
                                      ) extends Module {
  private val capacity = banking.capacity
  private val bankCount = banking.parallelism
  private val pointerWidth = math.max(1, log2Ceil(slots))
  private val slotCountWidth = math.max(1, log2Ceil(slots + 1))
  private val addressWidth = math.max(1, log2Ceil(capacity))

  private def next(index: UInt): UInt =
    if (slots == 1) 0.U(pointerWidth.W) else (index + 1.U)(pointerWidth - 1, 0)

  val io = IO(new Bundle {
    val read = Flipped(new StreamPort(new BankedReadRequest(capacity, parallelism, dataWidth, tagWidth)))
    val response = new StreamPort(new BankedReadResponse(parallelism, dataWidth, tagWidth))
    val running = Input(Bool())
    val acceptEnabled = Input(Bool())
    val sourceIsB = Input(Bool())
    val dataFromA = Input(Vec(parallelism, SInt(dataWidth.W)))
    val dataFromB = Input(Vec(parallelism, SInt(dataWidth.W)))
    val validFromA = Input(Vec(parallelism, Bool()))
    val validFromB = Input(Vec(parallelism, Bool()))
    val readEnable = Output(Vec(parallelism, Bool()))
    val address = Output(Vec(parallelism, UInt(addressWidth.W)))
    val count = Output(UInt(slotCountWidth.W))
  })

  private val laneIds = 0 until parallelism
  private val slotIds = 0 until slots
  private def zeroFlags(n: Int) = VecInit(Seq.fill(n)(false.B))

  val running = io.running
  val readHead = RegInit(0.U(pointerWidth.W))
  val readTail = RegInit(0.U(pointerWidth.W))
  val readCount = RegInit(0.U(slotCountWidth.W))
  val readUsed = RegInit(zeroFlags(slots))
  val requests = Reg(Vec(slots, new BankedReadRequest(capacity, parallelism, dataWidth, tagWidth)))
  // Reservation initializes lane state. Ownership gates accesses to unused slots.
  val needed = Reg(Vec(slots, Vec(parallelism, Bool())))
  val arrived = Reg(Vec(slots, Vec(parallelism, Bool())))
  val results = Reg(Vec(slots, Vec(parallelism, SInt(dataWidth.W))))
  // Deferred initialization qualifies a reservation before it can issue or deliver.
  val readInitialized = if (pipelinePlan.registerReadInitialization)
    Some(RegInit(zeroFlags(slots)).suggestName("readInitialized")) else None
  def afterInitialization(slot: UInt, available: Bool): Bool =
    readInitialized.map(r => r(slot) && available).getOrElse(available)
  private def complete(slot: UInt): Bool =
    afterInitialization(slot, readUsed(slot) && arrived(slot).asUInt.andR)

  private def driveResponse(out: BankedReadResponse, slot: UInt): Unit = {
    out.data := results(slot)
    out.laneValid := requests(slot).laneValid
    out.tag := requests(slot).tag
  }

  io.count := readCount
  if (pipelinePlan.registerResponse) {
    // Hold the reservation until external consumption. Never refill from the consumed single slot.
    val deliveryValid = RegInit(false.B)
    val delivery = Reg(new BankedReadResponse(parallelism, dataWidth, tagWidth))
    val deliveryHead = Mux(io.response.fire, next(readHead), readHead)
    val available = complete(deliveryHead) && !(io.response.fire && (slots == 1).B)
    when(!deliveryValid || io.response.fire) {
      deliveryValid := available
      when(available) {
        driveResponse(delivery, deliveryHead)
      }
    }
    io.response.valid := running && deliveryValid
    io.response.bits := delivery
  } else {
    io.response.valid := running && complete(readHead)
    driveResponse(io.response.bits, readHead)
  }
  // Wide configurations retire occupancy before offering the freed credit.
  val readSpace = if (pipelinePlan.registerReadAdmission) readCount < slots.U
    else readCount < slots.U || io.response.fire
  io.read.ready := running && io.acceptEnabled && readSpace

  // Classify the stored request once and retain classification through all issues.
  val classified = if (pipelinePlan.registerReadClassification)
    Some(RegInit(zeroFlags(slots)).suggestName("classified")) else None
  val classifying = classified.map(c => VecInit(slotIds.map(s =>
    afterInitialization(s.U, readUsed(s) && !c(s)))))
  classified.foreach { c =>
    for (s <- slotIds) { when(classifying.get(s)) { c(s) := true.B } }
    when(io.read.fire) { c(readTail) := false.B }
  }
  val classifiedBanks = if (pipelinePlan.registerReadClassification && !pipelinePlan.registerReadPortEligibility) Some(
    Reg(Vec(slots, Vec(parallelism, UInt(math.max(1, log2Ceil(bankCount)).W))))) else None
  classifiedBanks.foreach { saved =>
    for (s <- slotIds; lane <- laneIds) {
      when(classifying.get(s)) { saved(s)(lane) := banking.bank(requests(s).address(lane)) }
    }
  }
  val classifiedRows = if (pipelinePlan.registerReadClassification && !pipelinePlan.registerReadPortEligibility) Vector.tabulate(slots) { s =>
    Vector.tabulate(parallelism) { lane =>
      Vector.tabulate(lane) { other =>
        if (dualPortActivation && lane / bankCount != other / bankCount) false.B
        else {
          val sameRow = Reg(Bool()).suggestName("classifiedSameRow")
          when(classifying.get(s)) {
            sameRow := banking.row(requests(s).address(lane)) === banking.row(requests(s).address(other))
          }
          sameRow
        }
      }
    }
  } else Vector.empty[Vector[Vector[Bool]]]

  // Within a port's lane group, equal rows have the same first occurrence.
  // Compute that index once per reservation, independently of eligibility:
  // even a disabled lane can name a row, but only eligible lanes can issue.
  // This lets broadcast membership and the full address mux run in parallel.
  private val rowTags = if (pipelinePlan.registerReadPortEligibility &&
      addressWidth - banking.bankBits > banking.bankBits) {
    val tags = Reg(Vec(slots, Vec(parallelism, UInt(banking.bankBits.W))))
    for (s <- slotIds; lane <- laneIds) {
      val start = lane / bankCount * bankCount
      val row = banking.row(requests(s).address(lane))
      val earlier = (start until lane).map(i => row === banking.row(requests(s).address(i)))
      // Include self as the fallback. Isolate the lowest set bit with one
      // decrement rather than cascading a priority mux for every earlier lane.
      val hits = VecInit(earlier :+ true.B).asUInt
      when(classifying.get(s)) {
        tags(s)(lane) := (if (lane == start) 0.U else OHToUInt(hits & ~(hits - 1.U)))
      }
    }
    Some(tags)
  } else None

  // Port-local eligibility is initialized once, then cleared on issue.
  val readPortEligible = if (pipelinePlan.registerReadPortEligibility) Some(
    Reg(Vec(parallelism, Vec(slots, Vec(parallelism, Bool()))))) else None
  readPortEligible.foreach { saved =>
    for (port <- 0 until parallelism; s <- slotIds; lane <- laneIds) {
      when(classifying.get(s)) {
        saved(port)(s)(lane) := needed(s)(lane) && banking.matchesPort(requests(s).address(lane), lane, port, dualPortActivation)
      }
    }
  }

  val prepared = if (pipelinePlan.registerEligibility)
    Some(RegInit(zeroFlags(slots)).suggestName("prepared")) else None
  val preparing = prepared.map(p => VecInit(slotIds.map(s =>
    afterInitialization(s.U, readUsed(s) && !p(s) && classified.map(_(s)).getOrElse(true.B)))))
  prepared.foreach { p =>
    for (s <- slotIds) { when(preparing.get(s)) { p(s) := true.B } }
    // Allocation takes priority over preparation on same-edge slot reuse.
    when(io.read.fire) { p(readTail) := false.B }
  }

  val selectedCandidate = Wire(Vec(parallelism, Bool()))
  val readIssued = Wire(Vec(parallelism, Bool()))
  val selectedSlotOH = Wire(Vec(parallelism, Vec(slots, Bool())))
  val slotMasks = Wire(Vec(parallelism, Vec(slots, Vec(parallelism, Bool()))))
  val grantMask = Wire(Vec(parallelism, Vec(parallelism, Bool())))
  val grantAddress = Wire(Vec(parallelism, UInt(addressWidth.W)))
  val pending = Wire(Vec(parallelism, Bool()))
  val pendingSlot = Wire(Vec(parallelism, UInt(pointerWidth.W)))
  val pendingMask = Wire(Vec(parallelism, Vec(parallelism, Bool())))
  val responseData = Wire(Vec(parallelism, SInt(dataWidth.W)))

  // Share pairwise row comparisons across ports in the direct path.
  val equalRows = if (pipelinePlan.registerEligibility) Vector.empty[Vector[Vector[Bool]]] else Vector.tabulate(slots) { slot =>
    Vector.tabulate(parallelism) { lane =>
      Vector.tabulate(lane) { other =>
        banking.row(requests(slot).address(lane)) === banking.row(requests(slot).address(other))
      }
    }
  }
  private def selectAddress(lanes: Vec[Bool], addresses: Vec[UInt]): (UInt, UInt) = {
    val chosen = PriorityEncoderOH(lanes.asUInt)
    (chosen, Mux1H(laneIds.map(l => chosen(l) -> addresses(l))))
  }

  private def duplicateLane(lane: Int, chosen: UInt, rows: Vector[Vector[Bool]]): Bool =
    laneIds.map { other =>
      val sameRow = if (lane == other) true.B else rows(lane max other)(lane min other)
      chosen(other) && sameRow
    }.reduce(_ || _)

  for (bank <- 0 until parallelism) {
    // Build a candidate per port/slot, then arbitrate in circular slot order.
    val local = if (pipelinePlan.registerEligibility) {
      slotIds.map { slot =>
        val valid = RegInit(false.B)
        val address = Reg(UInt(addressWidth.W))
        val mask = Reg(Vec(parallelism, Bool()))
        slotMasks(bank)(slot) := mask
        // Refill only the candidate that issued.
        val replacing = io.read.fire && readTail === slot.U
        val consumed = readIssued(bank) && selectedSlotOH(bank)(slot)
        val captureCandidate = selectedCandidate(bank) && selectedSlotOH(bank)(slot)
        val addresses = requests(slot).address
        val lanes = VecInit(laneIds.map { lane =>
          // Exclude the current mask when computing the successor candidate.
          if (pipelinePlan.registerReadPortEligibility) {
            // Candidate valid qualifies the saved mask after slot replacement.
            readPortEligible.get(bank)(slot)(lane) && !(valid && mask(lane))
          } else needed(slot)(lane) && !(valid && mask(lane)) &&
            (if (pipelinePlan.registerReadClassification) {
              classifiedBanks.get(slot)(lane) === (if (dualPortActivation) bank / 2 else bank).U &&
                (!dualPortActivation || lane / bankCount == bank % 2).B
            } else banking.matchesPort(addresses(lane), lane, bank, dualPortActivation))
        })
        val (chosen, nextAddress) = selectAddress(lanes, addresses)
        val selectedTag = rowTags.map(tags => Mux1H(chosen.asBools, tags(slot)))
        val nextMask = VecInit(laneIds.map { lane =>
          if (selectedTag.isDefined) {
            lanes(lane) && rowTags.get(slot)(lane) === selectedTag.get
          } else if (pipelinePlan.registerReadClassification && !pipelinePlan.registerReadPortEligibility) {
            lanes(lane) && duplicateLane(lane, chosen, classifiedRows(slot))
          } else lanes(lane) && banking.row(addresses(lane)) === banking.row(nextAddress)
        })
        // Refill on issue and hold through stalls.
        when(preparing.get(slot) || captureCandidate) {
          valid := lanes.asUInt.orR
          address := nextAddress
          mask := nextMask
        }
        readPortEligible.foreach { saved =>
          for (lane <- laneIds) {
            when(consumed && mask(lane)) { saved(bank)(slot)(lane) := false.B }
          }
        }
        when(replacing) {
          valid := false.B
          // Only valid needs clearing on replacement.
        }
        Verification {
          when(valid && running) {
            assert(readUsed(slot), "Pipeline candidate lost transaction ownership")
            readInitialized.foreach(r => assert(r(slot), "Pipeline issued an uninitialized request"))
            assert(prepared.get(slot), "Pipeline issued an unprepared request")
            classified.foreach(c => assert(c(slot), "Pipeline issued an unclassified request"))
            assert(mask.asUInt.orR, "Valid pipeline candidate must own lanes")
            if (rowTags.isDefined) {
              for (lane <- laneIds) {
                val expected = readPortEligible.get(bank)(slot)(lane) && addresses(lane) === address
                assert(mask(lane) === expected, "Broadcast membership must match the complete address")
              }
            }
            assert((mask.asUInt & ~needed(slot).asUInt) === 0.U,
              "Pipeline candidate includes an already issued lane")
          }
        }
        (valid, address)
      }
    } else slotIds.map { slot =>
      val lanes = VecInit(laneIds.map { lane =>
        needed(slot)(lane) && banking.matchesPort(requests(slot).address(lane), lane, bank, dualPortActivation)
      })
      val (chosen, address) = selectAddress(lanes, requests(slot).address)
      for (l <- laneIds) {
        slotMasks(bank)(slot)(l) := lanes(l) && duplicateLane(l, chosen, equalRows(slot))
      }
      // Qualify candidate validity once per slot.
      (readUsed(slot) && lanes.asUInt.orR, address)
    }
    val candidates = VecInit(local.map(_._1)).asUInt
    val afterHead = VecInit(local.zipWithIndex.map { case ((valid, _), slot) => valid && slot.U >= readHead }).asUInt
    val selected = Mux(afterHead.orR, PriorityEncoderOH(afterHead), PriorityEncoderOH(candidates))
    selectedSlotOH(bank) := selected.asBools
    grantAddress(bank) := Mux1H(slotIds.map(s => selected(s) -> local(s)._2))
    grantMask(bank) := Mux1H(slotIds.map(s => selected(s) -> slotMasks(bank)(s)))
    selectedCandidate(bank) := candidates.orR
    readIssued(bank) := running && selectedCandidate(bank)
    when(readIssued(bank)) { assert(PopCount(selected) === 1.U, "Read grant must select one reserved slot") }
    pending(bank) := RegNext(readIssued(bank), false.B)
    // Reset stops physical issue immediately. Unowned payload can still update.
    val captureIssuePayload = if (pipelinePlan.registerEligibility) selectedCandidate(bank) else readIssued(bank)
    pendingSlot(bank) := RegEnable(OHToUInt(selected).pad(pointerWidth), captureIssuePayload)
    pendingMask(bank) := RegEnable(grantMask(bank), captureIssuePayload)
    val bufferB = RegEnable(io.sourceIsB, captureIssuePayload)
    responseData(bank) := (if (singleBuffer) io.dataFromA(bank)
      else Mux(bufferB, io.dataFromB(bank), io.dataFromA(bank)))
    when(pending(bank)) {
      assert(readUsed(pendingSlot(bank)), "RAM response without reserved transaction")
      if (!dualPortActivation) {
        assert((if (singleBuffer) io.validFromA(bank) else Mux(bufferB, io.validFromB(bank), io.validFromA(bank))),
          "Physical bank must respond one cycle after issue")
      }
    }
  }

  val responseCapture = if (pipelinePlan.registerRamResponse) {
    // Capture each returning word near its destination slot to limit fanout.
    val responseCaptureValid = RegNext(pending, zeroFlags(parallelism))
    val responseCaptureSlot = Reg(Vec(parallelism, UInt(pointerWidth.W)))
    val responseCaptureMask = Reg(Vec(parallelism, Vec(parallelism, Bool())))
    val responseCaptureData = Reg(Vec(slots, Vec(parallelism, SInt(dataWidth.W))))
    for (port <- 0 until parallelism) {
      when(pending(port)) {
        responseCaptureSlot(port) := pendingSlot(port)
        responseCaptureMask(port) := pendingMask(port)
      }
      for (slot <- slotIds) {
        when(pending(port) && pendingSlot(port) === slot.U) {
          responseCaptureData(slot)(port) := responseData(port)
        }
      }
      Verification {
        when(running && responseCaptureValid(port)) {
          assert(readUsed(responseCaptureSlot(port)), "Captured RAM response lost its reservation")
        }
        when(io.response.fire) {
          assert(!(responseCaptureValid(port) && responseCaptureSlot(port) === readHead),
            "Cannot retire a slot with an outstanding captured RAM response")
        }
      }
    }
    Some((responseCaptureValid, responseCaptureSlot, responseCaptureMask, responseCaptureData))
  } else None
  val assemblyPending = responseCapture.map(_._1).getOrElse(pending)
  val assemblySlot = responseCapture.map(_._2).getOrElse(pendingSlot)
  val assemblyMask = responseCapture.map(_._3).getOrElse(pendingMask)

  for (slot <- slotIds; lane <- laneIds) {
    val issued = laneIds.map { b =>
      readIssued(b) && selectedSlotOH(b)(slot) && slotMasks(b)(slot)(lane)
    }.reduce(_ || _)
    val returned = laneIds.map { b =>
      assemblyPending(b) && assemblySlot(b) === slot.U && assemblyMask(b)(lane)
    }
    when(issued) { needed(slot)(lane) := false.B }
    when(returned.reduce(_ || _)) {
      assert(!arrived(slot)(lane), "Duplicate RAM response")
      results(slot)(lane) := Mux1H(returned, responseCapture.map(_._4(slot)).getOrElse(responseData))
      arrived(slot)(lane) := true.B
    }
  }
  when(io.response.fire) {
    readUsed(readHead) := false.B
    readHead := next(readHead)
  }
  private def initializeLanes(req: BankedReadRequest, need: Vec[Bool],
                              done: Vec[Bool], data: Vec[SInt]): Unit = {
    for (lane <- laneIds) {
      val enabled = req.enable(lane) && req.laneValid(lane)
      need(lane) := enabled && req.address(lane) < capacity.U
      done(lane) := !enabled
      data(lane) := Mux(req.laneValid(lane), req.padding(lane), 0.S)
    }
  }

  readInitialized.foreach { ready =>
    for (slot <- slotIds) {
      when(readUsed(slot) && !ready(slot)) {
        ready(slot) := true.B
        initializeLanes(requests(slot), needed(slot), arrived(slot), results(slot))
      }
    }
    // Allocation takes priority when the retiring slot is reused.
    when(io.read.fire) { ready(readTail) := false.B }
    Verification {
      when(io.response.fire) {
        assert(ready(readHead), "Response from an uninitialized request")
      }
    }
  }
  when(io.read.fire) {
    requests(readTail) := io.read.bits
    readUsed(readTail) := true.B
    for (lane <- laneIds) {
      val enabled = io.read.bits.enable(lane) && io.read.bits.laneValid(lane)
      assert(!io.read.bits.enable(lane) || io.read.bits.laneValid(lane), "Inactive lane cannot enable RAM")
      when(enabled) { assert(io.read.bits.address(lane) < capacity.U, "Read address exceeds capacity") }
    }
    if (!pipelinePlan.registerReadInitialization) {
      initializeLanes(io.read.bits, needed(readTail), arrived(readTail), results(readTail))
    }
    readTail := next(readTail)
  }
  when(io.read.fire =/= io.response.fire) {
    readCount := Mux(io.read.fire, readCount + 1.U, readCount - 1.U)
  }

  io.readEnable := readIssued
  io.address := grantAddress

  Verification {
    assert(readCount === PopCount(readUsed), "Read reservation accounting mismatch")
    when(io.read.fire) {
      assert(!readUsed(readTail) || (io.response.fire && readHead === readTail),
        "Overwriting a read reservation")
    }
  }
}
