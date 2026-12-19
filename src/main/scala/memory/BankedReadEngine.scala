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
  private def allocating(slot: Int): Bool = io.read.fire && readTail === slot.U
  // Reduce before the FIFO-head mux. Partial results from a prior generation
  // must not survive reuse, even if initialization itself is deferred.
  private val completion = if (pipelinePlan.response.depth > 1) Some(VecInit(slotIds.map { s =>
    val clear = allocating(s) || !afterInitialization(s.U, readUsed(s))
    val issued = PipelineNetwork.partialAnd(pipelinePlan.response, needed(s).map(x => !x), clear)
    PipelineNetwork.delay(VecInit(issued).asUInt.andR, pipelinePlan.completionAlignment, clear)
  })) else None
  private def complete(slot: UInt): Bool =
    afterInitialization(slot, readUsed(slot) && completion.map(_(slot)).getOrElse(arrived(slot).asUInt.andR))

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
        Verification {
          assert(arrived(deliveryHead).asUInt.andR, "Delivery before all physical returns arrived")
        }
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

  // Decode the immutable request alongside range/padding initialization.
  // Preparation joins the two branches before any port consumes a lane.
  val classified = if (pipelinePlan.registerReadClassification)
    Some(RegInit(zeroFlags(slots)).suggestName("classified")) else None
  val classifying = classified.map(c => VecInit(slotIds.map(s => readUsed(s) && !c(s))))
  classified.foreach { c =>
    for (s <- slotIds) {
      val ready = PipelineNetwork.delay(classifying.get(s), pipelinePlan.classificationDepth - 1, allocating(s))
      when(ready) { c(s) := true.B }
    }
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

  // Both the tag tree and the port selectors use the first enabled occurrence
  // of the full address in this port half. Thus a winning lane's local number
  // is already its tag, even when earlier disabled lanes contain the same row.
  private val earlierMatches = if (pipelinePlan.eligibility.depth > 1 ||
      pipelinePlan.classification.kind == "selection") slotIds.map { s =>
    val req = requests(s)
    laneIds.map { lane =>
      (lane / bankCount * bankCount until lane).map { other =>
        req.enable(other) && req.laneValid(other) && req.address(other) === req.address(lane)
      }
    }
  } else Seq.empty
  private val addressTags = if (pipelinePlan.classification.kind == "selection") {
    val tags = Reg(Vec(slots, Vec(parallelism, UInt(banking.bankBits.W))))
    for (s <- slotIds) {
      val capture = PipelineNetwork.delay(classifying.get(s), pipelinePlan.classification.depth - 1, allocating(s))
      for (lane <- laneIds) {
        val earlier = earlierMatches(s)(lane)
        val matches = (0 until bankCount).map { i =>
          val valid = if (i < earlier.size) earlier(i) else (i == earlier.size).B
          PipelineNetwork.Choice(valid, i.U(banking.bankBits.W))
        }
        val first = PipelineNetwork.priority(pipelinePlan.classification, matches)
        when(capture) { tags(s)(lane) := first.payload }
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
        val req = requests(s)
        saved(port)(s)(lane) := req.enable(lane) && req.laneValid(lane) && req.address(lane) < capacity.U &&
          banking.matchesPort(req.address(lane), lane, port, dualPortActivation)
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

  // Deduplicate only within a physical port half. A disabled earlier lane
  // cannot represent an enabled one. The remaining mask stays lane-granular
  // through issue and return, even across different selector subtrees.
  private val representativePlan = pipelinePlan.representativeDistribution
  private val representatives = if (pipelinePlan.eligibility.depth > 1) Some(slotIds.map { s =>
    val req = requests(s)
    laneIds.map { lane =>
      val earlier = earlierMatches(s)(lane)
      val leader = if (earlier.isEmpty) true.B else !VecInit(earlier).asUInt.orR
      // The routed selector path previously crossed full-address equality,
      // duplicate reduction and priority. Finish equality at classification
      // and retain a local copy for each bounded group of physical ports.
      PipelineNetwork.distribute(representativePlan, leader) { (parent, level, branch) =>
        if (pipelinePlan.registerReadPortEligibility) {
          // Decode a bank prefix per branch so each registered copy serves
          // distinct ports. Unreachable lane/port combinations can disappear.
          val shift = banking.bankBits - log2Ceil(representativePlan.levels(level))
          val prefix = banking.bank(req.address(lane)) >> shift
          RegEnable(parent && prefix === branch.U, classifying.get(s))
        } else PipelineNetwork.preserve(RegEnable(parent, classifying.get(s)))
      }
    }
  }) else None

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
        val first = if (dualPortActivation) (bank % 2) * bankCount else 0
        val members = first until first + bankCount
        val tree = pipelinePlan.eligibility
        val (hasLane, chosen, nextAddress, selectedTag, capture) = if (tree.depth == 1) {
          val (oh, addr) = selectAddress(lanes, addresses)
          (lanes.asUInt.orR, oh, addr, addressTags.map(tags => Mux1H(oh.asBools, tags(slot))),
            preparing.get(slot) || captureCandidate)
        } else {
          val port = if (dualPortActivation) bank / 2 else bank
          val group = if (representativePlan.active) port / representativePlan.radix else 0
          val (best, advance) = PipelineNetwork.readPriority(tree, members.map { lane =>
            val key = if (addressTags.isDefined) (lane - first).U(banking.bankBits.W)
              else lane.U(log2Ceil(parallelism).W)
            PipelineNetwork.Choice(lanes(lane) && representatives.get(slot)(lane)(group), Cat(key, addresses(lane)))
          }, preparing.get(slot), captureCandidate, replacing)
          val key = best.payload >> addressWidth
          (best.valid, UIntToOH(key, parallelism), best.payload(addressWidth - 1, 0), addressTags.map(_ => key), advance)
        }
        // Broadcast to all still-owned lanes, including other subtrees.
        val nextMask = VecInit(laneIds.map { lane =>
          if (!members.contains(lane)) false.B
          else if (selectedTag.isDefined) {
            lanes(lane) && addressTags.get(slot)(lane) === selectedTag.get
          } else if (pipelinePlan.registerReadClassification && !pipelinePlan.registerReadPortEligibility) {
            lanes(lane) && duplicateLane(lane, chosen, classifiedRows(slot))
          } else lanes(lane) && banking.row(addresses(lane)) === banking.row(nextAddress)
        })
        when(capture) {
          valid := hasLane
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
            if (addressTags.isDefined) {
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

  // Branch by destination slot and then by reachable lane range. Every
  // replica carries its own slice of the issue mask, so simultaneous returns
  // to different slots cannot alias. A zero mask is a bubble.
  private case class Return(data: SInt, mask: UInt)
  private val distribution = pipelinePlan.ramResponse
  private val copies = pipelinePlan.ramResponseGroups / slots
  private val lanesPerCopy = if (copies == 0) bankCount else (bankCount + copies - 1) / copies
  private val returns = laneIds.map { port =>
    val first = if (dualPortActivation) port % 2 * bankCount else 0
    val root = Return(responseData(port), pendingMask(port).asUInt >> first)
    // Keep slot identity aligned until the branch where slot decode is local.
    val leaves = PipelineNetwork.distribute(distribution, (root, pending(port), pendingSlot(port))) {
      case ((parent, valid, slot), level, index) =>
        val leaf = level == distribution.depth - 1
        val selected = if (leaf) valid && slot === (index / copies).U else valid
        val responseCaptureValid = RegNext(selected, false.B)
        val responseCaptureData = PipelineNetwork.preserve(RegEnable(parent.data, selected))
        val low = if (leaf) index % copies * lanesPerCopy else 0
        val high = if (leaf) bankCount min (low + lanesPerCopy) else bankCount
        val mask = RegEnable(parent.mask(high - 1, low), selected)
        val nextSlot = if (leaf) (index / copies).U else RegEnable(slot, valid)
        Verification {
          when(running && responseCaptureValid) {
            assert(readUsed(nextSlot), "Captured RAM response lost its reservation")
            assert(!(io.response.fire && nextSlot === readHead),
              "Cannot retire a slot with an outstanding captured RAM response")
          }
        }
        (Return(responseCaptureData, mask), responseCaptureValid, nextSlot)
    }
    leaves
  }

  for (slot <- slotIds; lane <- laneIds) {
    val issued = laneIds.map { b =>
      readIssued(b) && selectedSlotOH(b)(slot) && slotMasks(b)(slot)(lane)
    }.reduce(_ || _)
    val returned = laneIds.filter(b => !distribution.active || !dualPortActivation || b % 2 == lane / bankCount).map { b =>
      if (distribution.active) {
        val local = lane % bankCount
        val (payload, valid, _) = returns(b)(slot * copies + local / lanesPerCopy)
        (valid && payload.mask(local % lanesPerCopy)) -> payload.data
      } else (pending(b) && pendingSlot(b) === slot.U && pendingMask(b)(lane)) -> responseData(b)
    }
    when(issued) { needed(slot)(lane) := false.B }
    when(VecInit(returned.map(_._1)).asUInt.orR) {
      assert(!arrived(slot)(lane), "Duplicate RAM response")
      results(slot)(lane) := Mux1H(returned)
      arrived(slot)(lane) := true.B
    }
  }
  when(io.response.fire) {
    readUsed(readHead) := false.B
    readHead := next(readHead)
  }
  private def initializeLanes(req: BankedReadRequest, need: Vec[Bool],
                              done: Vec[Bool], data: Vec[SInt], ids: Seq[Int] = laneIds): Unit = {
    for (lane <- ids) {
      val enabled = req.enable(lane) && req.laneValid(lane)
      need(lane) := enabled && req.address(lane) < capacity.U
      done(lane) := !enabled
      data(lane) := Mux(req.laneValid(lane), req.padding(lane), 0.S)
    }
  }

  readInitialized.foreach { ready =>
    for (slot <- slotIds) {
      for (group <- laneIds.grouped(pipelinePlan.initialization.radix)) {
        val initialize = PipelineNetwork.preserve(RegNext(allocating(slot), false.B))
        when(initialize) {
          initializeLanes(requests(slot), needed(slot), arrived(slot), results(slot), group)
        }
      }
      when(readUsed(slot) && !ready(slot)) { ready(slot) := true.B }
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
