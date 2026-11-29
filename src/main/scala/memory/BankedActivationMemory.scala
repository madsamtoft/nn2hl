package memory

import chisel3._
import chisel3.util._
import config.{Profiling, Verification}
import interfaces.StreamChecks

/** Shared ping-pong fabric for P>1 execution; P=1 retains MemoryHandler.
  * Each accepted read reserves a result slot through response consumption.
  * The optional dual-port layout partitions each tensor over P/2 shared arrays.
  * Banks choose the oldest requesting slot independently; only delivery is FIFO.
  */
class BankedActivationMemory(capacity: Int, parallelism: Int, dataWidth: Int,
                             queueDepth: Int = 0, tagWidth: Int = 8,
                             dualPortActivation: Boolean = false,
                             pipelining: Boolean = config.MemoryPipelining.enabled,
                             singleBuffer: Boolean = false) extends Module {
  require(parallelism > 0 && isPow2(parallelism))
  require(dataWidth > 0 && tagWidth > 0)
  require(!dualPortActivation || parallelism >= 2, "Dual-port activation layout requires P>=2")
  private val buffers = if (singleBuffer) 1 else 2
  val bankCount = if (dualPortActivation) parallelism / 2 else parallelism
  val banking = ActivationBanking(capacity, bankCount)
  // Contiguous lane halves use separate ports: lane b and lane b+P/2 can
  // access bank b together. A port arbitrates matching lanes oldest-first.
  private def matchesPort(address: UInt, lane: Int, port: Int): Bool =
    if (dualPortActivation) banking.bank(address) === (port / 2).U &&
      (lane / bankCount == port % 2).B
    else banking.bank(address) === port.U
  val slots: Int = if (queueDepth == 0) math.max(4, 2 * parallelism) else queueDepth
  val pipelinePlan = config.MemoryPipelining.plan(pipelining, parallelism, bankCount, slots, capacity, dataWidth)
  println(s"Activation memory: P=$parallelism banks=$bankCount slots=$slots pipelining=$pipelining $pipelinePlan")
  require(slots > 0 && isPow2(slots), "Transaction slots must be a positive power of two")
  private val pointerWidth = math.max(1, log2Ceil(slots))
  private val slotCountWidth = math.max(1, log2Ceil(slots + 1))
  private val elementCountWidth = math.max(1, log2Ceil(capacity + 1))
  val io = IO(new BankedActivationIO(capacity, parallelism, dataWidth, tagWidth))
  val banks = withReset(reset.asBool || io.restart) {
    if (dualPortActivation) Seq.empty[Seq[ActivationBank]] else Seq.tabulate(buffers, parallelism) { (buffer, bank) =>
      val memory = Module(new ActivationBank(banking.depths(bank), dataWidth))
      memory.suggestName(s"memory${if (buffer == 0) "A" else "B"}_bank_$bank")
      memory
    }
  }
  // Two ports share each partition; no tensor or partition is copied per lane.
  val dualBanks = if (dualPortActivation) Seq.tabulate(buffers, bankCount) { (buffer, bank) =>
    val memory = Module(new DualPortRAM(SInt(dataWidth.W), banking.depths(bank) max 1, useFpgaRam = true))
    memory.suggestName(s"memory${if (buffer == 0) "A" else "B"}_dual_$bank")
    memory
  } else Seq.empty[Seq[DualPortRAM[SInt]]]
  val traffic = if (Profiling.enabled) Some(IO(Output(new Bundle {
    val reads = UInt(log2Ceil(parallelism + 1).W)
    val writes = UInt(log2Ceil(parallelism + 1).W)
  }))) else None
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
    // Slot ownership/preparation gates all uses; initialize masks on reservation,
    // never broadcast hardware/model restart into unowned mask datapaths.
    val needed = Reg(Vec(slots, Vec(parallelism, Bool())))
    val arrived = Reg(Vec(slots, Vec(parallelism, Bool())))
    val results = Reg(Vec(slots, Vec(parallelism, SInt(dataWidth.W))))
    // Reserve the full request first, then initialize its lane state from that
    // immutable payload. Uninitialized reservations cannot issue or deliver,
    // including all-padding packets and a same-edge FIFO slot replacement.
    val readInitialized = if (pipelinePlan.registerReadInitialization)
      Some(RegInit(VecInit(Seq.fill(slots)(false.B))).suggestName("readInitialized")) else None
    def afterInitialization(slot: UInt, available: Bool): Bool =
      readInitialized.map(r => r(slot) && available).getOrElse(available)
    io.readBusy := readCount =/= 0.U
    if (pipelinePlan.registerResponse) {
      // Keep the reservation until external consumption, including while this
      // output register stalls. A consumed head may be replaced by the next
      // completed slot on the same edge; never bypass a newly accepted request.
      val deliveryValid = RegInit(false.B)
      val delivery = Reg(new BankedReadResponse(parallelism, dataWidth, tagWidth))
      val deliveryHead = Mux(io.response.fire, next(readHead), readHead)
      val available = afterInitialization(deliveryHead,
        readUsed(deliveryHead) && arrived(deliveryHead).asUInt.andR &&
          !(io.response.fire && (slots == 1).B))
      when(!deliveryValid || io.response.fire) {
        deliveryValid := available
        when(available) {
          delivery.data := results(deliveryHead)
          delivery.laneValid := requests(deliveryHead).laneValid
          delivery.tag := requests(deliveryHead).tag
        }
      }
      io.response.valid := running && deliveryValid
      io.response.bits := delivery
    } else {
      io.response.valid := afterInitialization(readHead,
        running && readUsed(readHead) && arrived(readHead).asUInt.andR)
      io.response.bits.data := results(readHead)
      io.response.bits.laneValid := requests(readHead).laneValid
      io.response.bits.tag := requests(readHead).tag
    }
    // At the wide response boundary, readiness uses retained occupancy only.
    // A full queue frees credit on consumption, then admits on the next clock;
    // response readiness cannot feed back through admission into wide payloads.
    val readSpace = if (pipelinePlan.registerReadAdmission) readCount < slots.U
      else readCount < slots.U || io.response.fire
    io.read.ready := running && sourceFull && (!active || (!loading && !finalQueued)) && readSpace

    // Seed candidates from registered requests, never from the traversal bus.
    // Reservations include this preparation cycle, even before a bank can issue.
    // Immutable classification belongs to the reserved request, not to a live
    // candidate. Hold it through all conflicting issues and external delivery.
    // This separates bank/duplicate comparisons from lane priority and removes
    // the selected-address -> row-comparison chain from candidate feedback.
    val classified = if (pipelinePlan.registerReadClassification)
      Some(RegInit(VecInit(Seq.fill(slots)(false.B))).suggestName("classified")) else None
    val classifying = classified.map(c => VecInit((0 until slots).map(s =>
      afterInitialization(s.U, readUsed(s) && !c(s)))))
    classified.foreach { c =>
      for (s <- 0 until slots) { when(classifying.get(s)) { c(s) := true.B } }
      when(io.read.fire) { c(readTail) := false.B }
    }
    val classifiedBanks = if (pipelinePlan.registerReadClassification && !pipelinePlan.registerReadPortEligibility) Some(
      Reg(Vec(slots, Vec(parallelism, UInt(math.max(1, log2Ceil(bankCount)).W))))) else None
    classifiedBanks.foreach { saved =>
      for (s <- 0 until slots; lane <- 0 until parallelism) {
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

    // Port-local physical eligibility is an alternative classification entry.
    // It changes only on initial classification or actual RAM issue. Keeping
    // it beside the candidate removes global needed/prepared fanout from its
    // priority/address/duplicate cone, without a quadratic row-selection mux.
    val readPortEligible = if (pipelinePlan.registerReadPortEligibility) Some(
      Reg(Vec(parallelism, Vec(slots, Vec(parallelism, Bool()))))) else None
    readPortEligible.foreach { saved =>
      for (port <- 0 until parallelism; s <- 0 until slots; lane <- 0 until parallelism) {
        when(classifying.get(s)) {
          saved(port)(s)(lane) := needed(s)(lane) && matchesPort(requests(s).address(lane), lane, port)
        }
      }
    }

    val prepared = if (pipelinePlan.registerEligibility)
      Some(RegInit(VecInit(Seq.fill(slots)(false.B))).suggestName("prepared")) else None
    val preparing = prepared.map(p => VecInit((0 until slots).map(s =>
      afterInitialization(s.U, readUsed(s) && !p(s) && classified.map(_(s)).getOrElse(true.B)))))
    prepared.foreach { p =>
      for (s <- 0 until slots) { when(preparing.get(s)) { p(s) := true.B } }
      // Acceptance wins over preparation when an all-padding slot is recycled.
      when(io.read.fire) { p(readTail) := false.B }
    }

    // Local selection may update unowned payload on a reset/restart edge.
    // Physical issue remains immediately gated by running; all ownership and
    // pending-valid registers use the existing synchronous reset. Separating
    // these enables avoids broadcasting restart into every mask/address CE.
    val selectedCandidate = Wire(Vec(parallelism, Bool()))
    val readGrant = Wire(Vec(parallelism, Bool()))
    val grantSlots = Wire(Vec(parallelism, Vec(slots, Bool())))
    val slotMasks = Wire(Vec(parallelism, Vec(slots, Vec(parallelism, Bool()))))
    val grantMask = Wire(Vec(parallelism, Vec(parallelism, Bool())))
    val grantAddress = Wire(Vec(parallelism, UInt(math.max(1, log2Ceil(capacity)).W)))
    val pending = Wire(Vec(parallelism, Bool()))
    val pendingSlot = Wire(Vec(parallelism, UInt(pointerWidth.W)))
    val pendingMask = Wire(Vec(parallelism, Vec(parallelism, Bool())))
    val responseData = Wire(Vec(parallelism, SInt(dataWidth.W)))

    // Address equality is independent of arbitration. Share each symmetric
    // row comparison across banks instead of comparing against a selected
    // address after lane priority. Candidate lanes already match the same bank.
    val equalRows = if (pipelinePlan.registerEligibility) Vector.empty[Vector[Vector[Bool]]] else Vector.tabulate(slots) { slot =>
      Vector.tabulate(parallelism) { lane =>
        Vector.tabulate(lane) { other =>
          banking.row(requests(slot).address(lane)) === banking.row(requests(slot).address(other))
        }
      }
    }
    for (bank <- 0 until parallelism) {
      // Static slot/lane selection avoids rotating dynamic Vec reads followed
      // by binary selection and another decode. Compute each slot's lowest
      // lane and duplicate mask in parallel, then select the oldest slot with
      // circular one-hot priority. The disabled branch retains the original
      // selector; enabled candidates hold their transaction until issue.
      val local = if (pipelinePlan.registerEligibility) {
        (0 until slots).map { slot =>
          val valid = RegInit(false.B)
          val address = Reg(UInt(math.max(1, log2Ceil(capacity)).W))
          val mask = Reg(Vec(parallelism, Bool()))
          slotMasks(bank)(slot) := mask
          // Refresh only this port's candidate after an issue. Other ports
          // cannot own its lanes. Slot identity is static, not re-encoded.
          val replacing = io.read.fire && readTail === slot.U
          val consumed = readGrant(bank) && grantSlots(bank)(slot)
          val captureCandidate = selectedCandidate(bank) && grantSlots(bank)(slot)
          val addresses = requests(slot).address
          val lanes = VecInit((0 until parallelism).map { lane =>
            // The first candidate uses all needed lanes; successor preparation
            // excludes the current mask without putting arbitration in its cone.
            if (pipelinePlan.registerReadPortEligibility) {
              // The candidate's own valid register owns the exclusion mask.
              // On slot replacement valid is cleared, so stale mask data cannot
              // exclude the new occupant. This avoids distributing admission to
              // every mask bit's reset pin; valid only qualifies this port/slot.
              readPortEligible.get(bank)(slot)(lane) && !(valid && mask(lane))
            } else needed(slot)(lane) && !(valid && mask(lane)) &&
              (if (pipelinePlan.registerReadClassification) {
                classifiedBanks.get(slot)(lane) === (if (dualPortActivation) bank / 2 else bank).U &&
                  (!dualPortActivation || lane / bankCount == bank % 2).B
              } else matchesPort(addresses(lane), lane, bank))
          })
          val chosen = PriorityEncoderOH(lanes.asUInt)
          val nextAddress = Mux1H((0 until parallelism).map(l => chosen(l) -> addresses(l)))
          val nextMask = VecInit((0 until parallelism).map { lane =>
            if (pipelinePlan.registerReadClassification && !pipelinePlan.registerReadPortEligibility) {
              val duplicate = (0 until parallelism).map { other =>
                val sameRow = if (lane == other) true.B
                  else classifiedRows(slot)(lane max other)(lane min other)
                chosen(other) && sameRow
              }.reduce(_ || _)
              lanes(lane) && duplicate
            } else lanes(lane) && banking.row(addresses(lane)) === banking.row(nextAddress)
          })
          // Hold stalled candidates; refill on consumption without an idle cycle.
          // New slot occupants enter only through registered preparation.
          when(preparing.get(slot) || captureCandidate) {
            valid := lanes.asUInt.orR
            address := nextAddress
            mask := nextMask
          }
          readPortEligible.foreach { saved =>
            for (lane <- 0 until parallelism) {
              when(consumed && mask(lane)) { saved(bank)(slot)(lane) := false.B }
            }
          }
          when(replacing) {
            valid := false.B
            // Mask data is unowned until a new candidate is prepared. Keeping
            // its initialization local avoids a global admission/reset load.
          }
          Verification {
            when(valid && running) {
              assert(readUsed(slot), "Pipeline candidate lost transaction ownership")
              readInitialized.foreach(r => assert(r(slot), "Pipeline issued an uninitialized request"))
              assert(prepared.get(slot), "Pipeline issued an unprepared request")
              classified.foreach(c => assert(c(slot), "Pipeline issued an unclassified request"))
              assert(mask.asUInt.orR, "Valid pipeline candidate must own lanes")
              assert((mask.asUInt & ~needed(slot).asUInt) === 0.U,
                "Pipeline candidate includes an already issued lane")
            }
          }
          (valid, address)
        }
      } else (0 until slots).map { slot =>
        val lanes = VecInit((0 until parallelism).map { lane =>
          needed(slot)(lane) && matchesPort(requests(slot).address(lane), lane, bank)
        })
        val chosen = PriorityEncoderOH(lanes.asUInt)
        val address = Mux1H((0 until parallelism).map(l => chosen(l) -> requests(slot).address(l)))
        for (l <- 0 until parallelism) {
          val duplicate = (0 until parallelism).map { other =>
            val sameRow = if (l == other) true.B else equalRows(slot)(l max other)(l min other)
            chosen(other) && sameRow
          }.reduce(_ || _)
          slotMasks(bank)(slot)(l) := lanes(l) && duplicate
        }
        // An unused slot cannot win; its validity need not fan out through
        // every lane's priority and broadcast logic.
        (readUsed(slot) && lanes.asUInt.orR, address)
      }
      val candidates = VecInit(local.map(_._1)).asUInt
      val afterHead = VecInit(local.zipWithIndex.map { case ((valid, _), slot) => valid && slot.U >= readHead }).asUInt
      val selected = Mux(afterHead.orR, PriorityEncoderOH(afterHead), PriorityEncoderOH(candidates))
      grantSlots(bank) := selected.asBools
      grantAddress(bank) := Mux1H((0 until slots).map(s => selected(s) -> local(s)._2))
      grantMask(bank) := Mux1H((0 until slots).map(s => selected(s) -> slotMasks(bank)(s)))
      selectedCandidate(bank) := candidates.orR
      readGrant(bank) := running && selectedCandidate(bank)
      when(readGrant(bank)) { assert(PopCount(selected) === 1.U, "Read grant must select one reserved slot") }
      pending(bank) := RegNext(readGrant(bank), false.B)
      val captureIssuePayload = if (pipelinePlan.registerEligibility) selectedCandidate(bank) else readGrant(bank)
      pendingSlot(bank) := RegEnable(OHToUInt(selected).pad(pointerWidth), captureIssuePayload)
      pendingMask(bank) := RegEnable(grantMask(bank), captureIssuePayload)
      val bufferB = RegEnable(sourceIsB, captureIssuePayload)
      responseData(bank) := (if (singleBuffer) {
        if (dualPortActivation) {
          if (bank % 2 == 0) dualBanks(0)(bank / 2).io.q_a else dualBanks(0)(bank / 2).io.q_b
        } else banks(0)(bank).io.readData
      } else if (dualPortActivation) {
        val a = if (bank % 2 == 0) dualBanks(0)(bank / 2).io.q_a else dualBanks(0)(bank / 2).io.q_b
        val b = if (bank % 2 == 0) dualBanks(1)(bank / 2).io.q_a else dualBanks(1)(bank / 2).io.q_b
        Mux(bufferB, b, a)
      } else Mux(bufferB, banks(1)(bank).io.readData, banks(0)(bank).io.readData))
      when(pending(bank)) {
        assert(readUsed(pendingSlot(bank)), "RAM response without reserved transaction")
        if (!dualPortActivation) {
          assert((if (singleBuffer) banks(0)(bank).io.readValid else
            Mux(bufferB, banks(1)(bank).io.readValid, banks(0)(bank).io.readValid)),
            "Physical bank must respond one cycle after issue")
        }
      }
    }

    val responseCapture = if (pipelinePlan.registerRamResponse) {
      // Physical returns cannot stall. Capture one response per port per clock,
      // including the actual issued slot/mask. Each slot's narrow data copy
      // drives only its lane reconstruction, rather than fanning BRAM data out
      // across all slots. Validity and identity are shared per physical port.
      val responseCaptureValid = RegNext(pending, VecInit(Seq.fill(parallelism)(false.B)))
      val responseCaptureSlot = Reg(Vec(parallelism, UInt(pointerWidth.W)))
      val responseCaptureMask = Reg(Vec(parallelism, Vec(parallelism, Bool())))
      val responseCaptureData = Reg(Vec(slots, Vec(parallelism, SInt(dataWidth.W))))
      for (port <- 0 until parallelism) {
        when(pending(port)) {
          responseCaptureSlot(port) := pendingSlot(port)
          responseCaptureMask(port) := pendingMask(port)
        }
        for (slot <- 0 until slots) {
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

    for (slot <- 0 until slots; lane <- 0 until parallelism) {
      val issued = (0 until parallelism).map { b =>
        readGrant(b) && grantSlots(b)(slot) && slotMasks(b)(slot)(lane)
      }.reduce(_ || _)
      val returned = (0 until parallelism).map { b =>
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
    readInitialized.foreach { ready =>
      for (slot <- 0 until slots) {
        when(readUsed(slot) && !ready(slot)) {
          ready(slot) := true.B
          for (lane <- 0 until parallelism) {
            val request = requests(slot)
            val enabled = request.enable(lane) && request.laneValid(lane)
            needed(slot)(lane) := enabled && request.address(lane) < capacity.U
            arrived(slot)(lane) := !enabled
            results(slot)(lane) := Mux(request.laneValid(lane), request.padding(lane), 0.S)
          }
        }
      }
      // Acceptance wins if a consumed slot is replaced on this edge.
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
      for (lane <- 0 until parallelism) {
        val enabled = io.read.bits.enable(lane) && io.read.bits.laneValid(lane)
        assert(!io.read.bits.enable(lane) || io.read.bits.laneValid(lane), "Inactive lane cannot enable RAM")
        when(enabled) { assert(io.read.bits.address(lane) < capacity.U, "Read address exceeds capacity") }
        if (!pipelinePlan.registerReadInitialization) {
          needed(readTail)(lane) := enabled && io.read.bits.address(lane) < capacity.U
          arrived(readTail)(lane) := !enabled
          results(readTail)(lane) := Mux(io.read.bits.laneValid(lane), io.read.bits.padding(lane), 0.S)
        }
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
    val remaining = Reg(Vec(slots, Vec(parallelism, Bool())))
    val writeGrant = Wire(Vec(parallelism, Bool()))
    val writeSelect = Wire(Vec(parallelism, Vec(parallelism, Bool())))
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
        writeGrant(bank) := running && commandValid(bank)
        writeSelect(bank) := UIntToOH(commandLane(bank), parallelism).asBools
        writeAddress(bank) := commandAddress(bank)
        writeData(bank) := commandData(bank)
        Verification {
          when(writeGrant(bank)) {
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
        val unissued = Reg(Vec(slots, Vec(parallelism, Bool())))
        val preparingWrite = VecInit((0 until slots).map(s => writeUsed(s) && !writePrepared(s)))
        val consumed = Wire(Vec(parallelism, Vec(slots, Bool())))
        val captured = if (pipelinePlan.registerWriteCompletion) Some(Wire(Vec(parallelism, Bool()))) else None
        val portLast = if (pipelinePlan.registerWriteCompletion) Some(Wire(Vec(parallelism, Bool()))) else None
        for (s <- 0 until slots) {
          when(preparingWrite(s)) { writePrepared(s) := true.B }
          when(VecInit((0 until parallelism).map(b => consumed(b)(s))).asUInt.orR) {
            writePrepared(s) := false.B
          }
        }
        for (bank <- 0 until parallelism) {
          val candidates = (0 until slots).map { slot =>
            val writeCandidateValid = RegInit(false.B)
            val writeCandidateAddress = Reg(UInt(math.max(1, log2Ceil(capacity)).W))
            val writeCandidateData = Reg(SInt(dataWidth.W))
            val writeCandidateLane = Reg(UInt(math.max(1, log2Ceil(parallelism)).W))
            val writeCandidateLast = if (pipelinePlan.registerWriteCompletion)
              Some(RegInit(false.B).suggestName("writeCandidateLast")) else None
            val lanes = VecInit((0 until parallelism).map { lane =>
              unissued(slot)(lane) && matchesPort(writes(slot).address(lane), lane, bank)
            })
            val chosen = PriorityEncoderOH(lanes.asUInt)
            when(preparingWrite(slot)) {
              writeCandidateValid := lanes.asUInt.orR
              writeCandidateLane := OHToUInt(chosen)
              writeCandidateAddress := Mux1H(chosen.asBools, writes(slot).address)
              writeCandidateData := Mux1H(chosen.asBools, writes(slot).data)
              // All ports co-capture their final-lane status from the same
              // registered reservation snapshot, including empty ports.
              writeCandidateLast.foreach(_ := !(lanes.asUInt & ~chosen).orR)
            }
            for (lane <- 0 until parallelism) {
              when(consumed(bank)(slot) && writeCandidateLane === lane.U) {
                unissued(slot)(lane) := false.B
              }
            }
            when(io.write.fire && writeTail === slot.U) { writeCandidateValid := false.B }
            Verification {
              when(writePrepared(slot) && writeCandidateValid && running) {
                assert(writeUsed(slot) && writePrepared(slot), "Write candidate lost slot ownership")
                assert(unissued(slot)(writeCandidateLane) && remaining(slot)(writeCandidateLane),
                  "Write candidate was already reserved or committed")
                writeCandidateLast.foreach { last =>
                  assert(last === !(lanes.asUInt & ~UIntToOH(writeCandidateLane, parallelism)).orR,
                    "Write candidate completion metadata is stale")
                }
              }
            }
            (writeCandidateValid, writeCandidateAddress, writeCandidateData, writeCandidateLane,
              writeCandidateLast.getOrElse(true.B))
          }
          val valid = running && active && writeUsed(selectionHead) && writePrepared(selectionHead) &&
            VecInit(candidates.map(_._1))(selectionHead)
          commandValid(bank) := valid
          captured.foreach(_(bank) := valid)
          portLast.foreach(_(bank) := !valid || VecInit(candidates.map(_._5))(selectionHead))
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
          commandFinal := captured.get.asUInt.orR && portLast.get.asUInt.andR
          registeredRetire.get := running && commandFinal
          Verification {
            when(running && commandFinal) {
              assert(active && commandValid.asUInt.orR && writeUsed(commandSlot) && commandSlot === writeHead,
                "Final write tag without its physical command/head reservation")
            }
          }
        }
        // Packet replacement wins over successor preparation/reservation when
        // a full queue retires and accepts on the same edge. No input bypass.
        when(io.write.fire) {
          writePrepared(writeTail) := false.B
          for (lane <- 0 until parallelism) {
            unissued(writeTail)(lane) := io.write.bits.enable(lane) && io.write.bits.address(lane) < capacity.U
          }
        }
      } else for (bank <- 0 until parallelism) {
        val candidates = VecInit((0 until parallelism).map { lane =>
          val inFlight = commandValid(bank) && commandSlot === selectionHead && commandLane(bank) === lane.U
          remaining(selectionHead)(lane) && !inFlight && matchesPort(packet.address(lane), lane, bank)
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
        headRemaining(lane) && matchesPort(headWrite.address(lane), lane, bank)
      })
      writeGrant(bank) := running && active && writeUsed(writeHead) && candidates.asUInt.orR
      // Keep the lowest-lane grant one-hot through selection and commit.
      // Encoding then dynamically indexing the packet adds a decode/mux cone
      // to every bank; neither data selection nor a binary lane is needed by ready.
      writeSelect(bank) := PriorityEncoderOH(candidates.asUInt).asBools
      writeAddress(bank) := Mux1H(writeSelect(bank), headWrite.address)
      writeData(bank) := Mux1H(writeSelect(bank), headWrite.data)
    }
    val written = VecInit((0 until parallelism).map { lane =>
      (0 until parallelism).map(b => writeGrant(b) && writeSelect(b)(lane)).reduce(_ || _)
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

    for (buffer <- 0 until buffers; bank <- 0 until parallelism) {
      val isSource = sourceIsB === (buffer == 1).B
      val isDestination = if (singleBuffer) true.B else Mux(loading, (buffer == 0).B, !isSource)
      if (dualPortActivation) {
        val memory = dualBanks(buffer)(bank / 2)
        val writing = writeGrant(bank) && isDestination
        val address = banking.row(Mux(writing, writeAddress(bank), grantAddress(bank)))
        if (bank % 2 == 0) {
          memory.io.en_a := (readGrant(bank) && isSource) || writing
          memory.io.addr_a := address
          memory.io.data_a := writeData(bank)
          memory.io.wren_a := writing
        } else {
          memory.io.en_b := (readGrant(bank) && isSource) || writing
          memory.io.addr_b := address
          memory.io.data_b := writeData(bank)
          memory.io.wren_b := writing
        }
      } else {
        val memory = banks(buffer)(bank)
        memory.io.readEnable := readGrant(bank) && isSource
        memory.io.readRow := banking.row(grantAddress(bank))
        memory.io.writeEnable := writeGrant(bank) && isDestination
        memory.io.writeRow := banking.row(writeAddress(bank))
        memory.io.writeData := writeData(bank)
      }
    }
    traffic.foreach { t =>
      t.reads := PopCount(readGrant)
      t.writes := PopCount(writeGrant)
    }

    io.configure.ready := running && !active && readCount === 0.U && writeCount === 0.U &&
      (if (singleBuffer) io.configure.bits.load else Mux(io.configure.bits.load, !sourceFull, sourceFull))
    when(io.configure.fire) {
      assert(io.configure.bits.length > 0.U && io.configure.bits.length <= capacity.U,
        "Tensor length exceeds capacity")
      if (singleBuffer) {
        assert(io.configure.bits.load, "Single-buffer storage only accepts complete replacement fills")
        sourceFull := false.B
      }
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
      sourceIsB := (if (singleBuffer) false.B else Mux(loading, false.B, !sourceIsB))
    }

    // Diagnostic-only occupancy and fill/drain measurements. Reservations
    // include all pipeline state, so these counts span acceptance to commit
    // (writes) or external consumption (reads), not just physical RAM issue.
    Profiling {
      val peakReads = RegInit(0.U(slotCountWidth.W))
      val peakWrites = RegInit(0.U(slotCountWidth.W))
      val readsIssued = RegInit(0.U(64.W))
      val writesIssued = RegInit(0.U(64.W))
      val drainCycles = RegInit(0.U(64.W))
      when(io.configure.fire) {
        peakReads := 0.U; peakWrites := 0.U
        readsIssued := 0.U; writesIssued := 0.U; drainCycles := 0.U
      }.elsewhen(active) {
        when(readCount > peakReads) { peakReads := readCount }
        when(writeCount > peakWrites) { peakWrites := writeCount }
        readsIssued := readsIssued + PopCount(readGrant)
        writesIssued := writesIssued + PopCount(writeGrant)
        when(finalQueued) { drainCycles := drainCycles + 1.U }
      }
      when(io.completed) {
        printf(p"MEMORY-MEASURE P=${parallelism.U} load=$loading peak_read_slots=$peakReads peak_write_slots=$peakWrites physical_reads=$readsIssued physical_writes=$writesIssued final_enqueue_to_complete=$drainCycles\n")
      }
    }

    // Verification-only history catches duplicates across transactions as well
    // as within one beat, without adding a capacity-sized bitmap to FPGA RTL.
    Verification {
      assert(writeRetire === (running && writeUsed(writeHead) &&
        (headRemaining.asUInt & ~written.asUInt) === 0.U), "Write retirement must match physical commits")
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
