package memory

import config.MemoryPipelining
import org.scalatest.flatspec.AnyFlatSpec

class MemoryPipeliningSpec extends AnyFlatSpec with chiseltest.ChiselScalatestTester {
  behavior of "structural memory pipeline selection"
  it should "accept only binary dual-port property values and default to disabled" in {
    val key = "nn2hl.dualPortActivation"
    val saved = sys.props.remove(key)
    try {
      assert(!config.HardwareConfig.dualPortEnabled)
      for (value <- Seq("0", "1")) {
        sys.props(key) = value
        assert(config.HardwareConfig.dualPortEnabled == (value == "1"))
      }
      for (value <- Seq("true", "false", "2", "")) {
        sys.props(key) = value
        intercept[IllegalArgumentException] { config.HardwareConfig.dualPortEnabled }
      }
    } finally {
      sys.props.remove(key)
      saved.foreach(value => sys.props(key) = value)
    }
  }

  it should "add write delivery and topology-local lane controls only at high parallelism" in {
    for (p <- Seq(1, 2, 4, 8, 16, 32, 64); enabled <- Seq(false, true)) {
      val plan = MemoryPipelining.architecturalPlan(enabled, p, Seq(p, 1))
      val selected = enabled && p >= 16
      assert(plan.fabricWriteDepth == (if (selected) 1 else 0))
      assert(plan.writeCapacity == (if (selected) 2 else 0))
      assert(plan.controlGroupSize == (if (selected) 8 else 0))
    }
    assert(MemoryPipelining.architecturalPlan(true, 64, Seq(1)).controlLatency == 0)
    assert(MemoryPipelining.architecturalPlan(true, 64, Seq.empty).writeCapacity == 0)
  }
  it should "select paired Add operand delivery from aggregate input geometry" in {
    assert(MemoryPipelining.addOperandPlan(true, 16, 8, 8).registered)
    assert(MemoryPipelining.addOperandPlan(true, 8, 16, 16).registered)
    assert(!MemoryPipelining.addOperandPlan(true, 8, 8, 8).registered)
    assert(!MemoryPipelining.addOperandPlan(false, 16, 8, 8).registered)
    assert(!MemoryPipelining.addOperandPlan(true, 1, 128, 128).registered)
    assert(MemoryPipelining.addOperandPlan(true, 16, 8, 8).latency == 1)
  }
  it should "localize snapshot commit using storage geometry" in {
    assert(MemoryPipelining.replayPlan(true, 16, 288, 8).registerSnapshot)
    assert(MemoryPipelining.replayPlan(true, 2, 16, 8).registerSnapshot)
    assert(!MemoryPipelining.replayPlan(true, 16, 9, 8).registerSnapshot)
    assert(!MemoryPipelining.replayPlan(false, 16, 288, 8).registerSnapshot)
    assert(MemoryPipelining.replayPlan(true, 16, 288, 8).registered)
    assert(MemoryPipelining.replayPlan(true, 16, 288, 8).registerParameters)
  }
  it should "separate large snapshot selection from replicated replay delivery" in {
    assert(MemoryPipelining.replayPlan(true, 32, 288, 8).registered)
    assert(MemoryPipelining.replayPlan(true, 8, 9, 32).registered)
    assert(!MemoryPipelining.replayPlan(false, 32, 288, 8).registered)
    assert(MemoryPipelining.replayPlan(true, 16, 288, 8).registered)
    assert(!MemoryPipelining.replayPlan(true, 32, 9, 8).registered)
    assert(!MemoryPipelining.replayPlan(true, 1, 288, 256).registered)
    assert(MemoryPipelining.replayPlan(true, 32, 288, 8).latency == 3)
  }
  it should "cut replicated non-power-of-two request initialization after reservation" in {
    assert(MemoryPipelining.plan(true, 32, 16, 4, 25088).registerReadInitialization)
    assert(MemoryPipelining.plan(true, 32, 32, 4, 25088).registerReadInitialization)
    assert(MemoryPipelining.plan(true, 16, 8, 4, 25088).registerReadInitialization)
    assert(MemoryPipelining.plan(true, 16, 8, 8, 25088).registerReadInitialization)
    assert(!MemoryPipelining.plan(true, 32, 16, 4, 32768).registerReadInitialization)
    assert(MemoryPipelining.plan(true, 32, 16, 4, 17).registerReadInitialization)
    val reported = MemoryPipelining.plan(true, 8, 4, 4, 25088)
    assert(reported.readInitializationTerms == 480L)
    assert(reported.registerReadInitialization)
    assert(!MemoryPipelining.plan(true, 8, 4, 4, 129).registerReadInitialization)
    assert(!MemoryPipelining.plan(true, 8, 4, 4, 127).registerReadInitialization)
    assert(!MemoryPipelining.plan(false, 8, 4, 4, 25088).registerReadInitialization)
    assert(!MemoryPipelining.plan(false, 32, 16, 4, 25088).registerReadInitialization)
    val selected = MemoryPipelining.plan(true, 32, 16, 4, 25088)
    assert(selected.readInitializationTerms == 1920L)
    assert(selected.tagOverlap == 1 && selected.preparationDepth == 1)
    assert(selected.completionFromIssue && selected.completionAlignment == 1)
    assert(selected.additionalReadLatency == 5 && selected.additionalWriteLatency == 3)
    assert(selected.boundaries.head == "read-initialization")
  }
  it should "select result delivery from active output geometry rather than requested P" in {
    assert(!MemoryPipelining.resultPlan(false, 32, 8).registered)
    assert(!MemoryPipelining.resultPlan(true, 16, 8).registered)
    assert(MemoryPipelining.resultPlan(true, 32, 8).registered)
    assert(MemoryPipelining.resultPlan(true, 8, 32).registered)
    assert(!MemoryPipelining.resultPlan(true, 10, 8).registered)
    assert(!MemoryPipelining.resultPlan(true, 1, 256).registered)
    assert(MemoryPipelining.resultPlan(true, 32, 8).latency == 1)
  }
  it should "select coherent stage control using aggregate scalar replication" in {
    val wide = Seq.fill(5)(32) ++ Seq(10, 1)
    assert(MemoryPipelining.stageControlPlan(true, wide).registered)
    assert(MemoryPipelining.stageControlPlan(true, wide).latency == 1)
    assert(!MemoryPipelining.stageControlPlan(false, wide).registered)
    assert(!MemoryPipelining.stageControlPlan(true, Seq.fill(5)(16) ++ Seq(10, 1)).registered)
    assert(!MemoryPipelining.stageControlPlan(true, Seq.fill(4)(32)).registered)
    assert(MemoryPipelining.stageControlPlan(true, Seq.fill(17)(8)).registered)
    assert(!MemoryPipelining.stageControlPlan(true, Seq(1024)).registered)
    assert(!MemoryPipelining.stageControlPlan(true, Seq.empty).registered)
  }
  it should "select supported transaction boundaries using fabric geometry" in {
    for (lanes <- Seq(1, 2, 4, 8, 16, 32); slots <- Seq(1, 2, 4, 8); capacity <- Seq(1, 17, 4096)) {
      for (banks <- Seq(lanes, (lanes / 2) max 1).distinct) {
        val disabled = MemoryPipelining.plan(false, lanes, banks, slots, capacity)
        val enabled = MemoryPipelining.plan(true, lanes, banks, slots, capacity)
        assert(disabled.depth == 0)
        assert(enabled.estimatedLevels == disabled.estimatedLevels)
        assert(enabled.registerEligibility == (banks > 1 && slots > 1 && enabled.estimatedLevels > 6))
        assert(enabled.registerWriteCommand == enabled.registerEligibility)
        assert(enabled.registerWriteEligibility == (enabled.registerEligibility && enabled.estimatedLevels > 10))
        assert(enabled.registerWriteCompletion == (enabled.registerWriteEligibility && enabled.completionLevels > 6))
        assert(enabled.registerReadClassification == (enabled.registerEligibility && enabled.estimatedLevels > 12))
        assert(!enabled.registerReadPortEligibility || enabled.registerReadClassification)
        assert(!disabled.registerReadPortEligibility)
        assert(!disabled.registerRamResponse)
        assert(!disabled.registerReadInitialization)
        assert(enabled.ramResponseGroups == (if (enabled.registerRamResponse) slots else 0))
        assert(enabled.registerResponse == (slots > 1 && enabled.completionLevels > 6))
        assert(enabled.depth == enabled.additionalReadLatency.max(enabled.additionalWriteLatency))
        assert(disabled.boundaries.isEmpty)
      }
    }
    assert(MemoryPipelining.plan(true, 2, 1, 4, 17).depth == 0)
    assert(MemoryPipelining.plan(true, 2, 1, 8, 17).depth == 0)
    // Same lanes, different arbitration fan-in: selection is not a P threshold.
    assert(MemoryPipelining.plan(true, 2, 2, 2, 17).depth == 0)
    assert(MemoryPipelining.plan(true, 2, 2, 4, 17).depth == 1)
    // Read initialization is registered when the estimated terms reach the budget of 480.
    val belowBudgetRead = MemoryPipelining.plan(true, 16, 8, 4, 17)
    assert(belowBudgetRead.readInitializationTerms == 320L)
    assert(!belowBudgetRead.registerReadInitialization)
    assert(belowBudgetRead.additionalReadLatency == 2)

    val initializedRead = MemoryPipelining.plan(true, 16, 8, 4, 25088)
    assert(initializedRead.readInitializationTerms == 960L)
    assert(initializedRead.registerReadInitialization)
    assert(initializedRead.additionalReadLatency == 3)
    
    val powerOfTwoRead = MemoryPipelining.plan(true, 16, 8, 4, 16)
    assert(!powerOfTwoRead.registerReadInitialization)
    assert(powerOfTwoRead.additionalReadLatency == 2)
    assert(!MemoryPipelining.plan(true, 16, 8, 1, 17).registerResponse)
    assert(MemoryPipelining.plan(true, 16, 16, 4, 4096).readClassificationFormat == "row-relations")
    assert(MemoryPipelining.plan(true, 32, 16, 4, 4096).readClassificationFormat == "port-lanes")
    assert(MemoryPipelining.plan(true, 16, 16, 8, 4096).readClassificationFormat == "port-lanes")
    // Port count, reservation fanout and word width all affect return capture.
    assert(!MemoryPipelining.plan(true, 16, 16, 4, 4096, 8).registerRamResponse)
    assert(!MemoryPipelining.plan(true, 16, 8, 4, 4096, 8).registerRamResponse)
    assert(MemoryPipelining.plan(true, 32, 16, 4, 4096, 8).registerRamResponse)
    assert(MemoryPipelining.plan(true, 16, 16, 8, 4096, 8).registerRamResponse)
    assert(MemoryPipelining.plan(true, 16, 16, 4, 4096, 16).registerRamResponse)
    assert(!MemoryPipelining.plan(true, 32, 16, 4, 1, 8).registerRamResponse)
    assert(!MemoryPipelining.plan(true, 32, 16, 1, 4096, 8).registerRamResponse)
  }
  it should "grow only the constrained dimension at budget crossings" in {
    def fabric(p: Int, width: Int = 8) = MemoryPipelining.plan(true, p, p, 4, 25088, width)
    assert(fabric(8).eligibility.levels == Vector(1))
    assert(fabric(16).eligibility.levels == Vector(2, 1))
    assert(fabric(64).writeEligibility.levels == Vector(8, 1))
    assert(fabric(128).writeEligibility.levels == Vector(16, 2, 1))
    assert(fabric(128).writeCommand.levels == Vector(2, 1))
    assert(fabric(128).writeRefillInterval == 5)
    assert(fabric(16).response.levels == Vector(2, 1))
    assert(fabric(16).representativeDistribution.levels == Vector(2))
    assert(fabric(16).preparationDepth == 1 && fabric(16).completionFromIssue)
    assert(fabric(16).additionalReadLatency == 4)
    assert(fabric(16, 16).completionAlignment == 1 && fabric(16, 16).additionalReadLatency == 5)
    assert(fabric(16, 512).completionAlignment == 2 && fabric(16, 512).additionalReadLatency == 6)
    assert(fabric(128).representativeDistribution.levels == Vector(2, 16))
    assert(fabric(16).initialization.levels == Vector(2))
    assert(fabric(32).initialization.levels == Vector(4))
    assert(fabric(32).ramResponse.levels == Vector(4))
    assert(fabric(32, 16).ramResponse.levels == Vector(8))
    assert(fabric(64).ramResponse.levels == Vector(2, 16))
    assert(MemoryPipelining.architecturalPlan(true, 128, Seq(65)).control.levels == Vector(2, 9))
    val replay = MemoryPipelining.replayPlan(true, 32, 288, 8)
    assert(replay.selection.levels == Vector(18, 2, 1))
    assert(replay.broadcast.levels == Vector(2) && replay.snapshot.levels == Vector(2, 18))
    assert(MemoryPipelining.addOperandPlan(true, 33, 8, 8).groups.levels == Vector(3))
    assert(MemoryPipelining.resultPlan(true, 64, 8).groups.levels == Vector(4))
    assert(MemoryPipelining.plan(false, 128, 128, 4, 25088).networks.isEmpty)
  }

  it should "advance only the winning subtree across stalls and a three-level refill" in {
    import chisel3._
    import chisel3.util._
    import chiseltest._
    val tree = MemoryPipelining.plan(true, 128, 128, 4, 257).eligibility
    class Harness extends Module {
      val io = IO(new Bundle {
        val load = Input(Bool())
        val mask = Input(UInt(128.W))
        val out = Decoupled(UInt(7.W))
      })
      val (best, capture) = PipelineNetwork.readPriority(tree,
        (0 until 128).map(i => PipelineNetwork.Choice(io.mask(i), i.U(7.W))),
        io.load, io.out.fire, false.B)
      io.out.valid := RegEnable(best.valid, false.B, capture)
      io.out.bits := RegEnable(best.payload, capture)
    }
    test(new Harness) { dut =>
      for (ids <- Seq(0 until 128, Seq(1, 8, 63, 64, 79, 127))) {
        dut.io.load.poke(true.B)
        dut.io.out.ready.poke(false.B)
        dut.io.mask.poke(ids.map(i => BigInt(1) << i).sum.U)
        dut.clock.step()
        dut.io.load.poke(false.B)
        dut.io.mask.poke(0.U)
        for (_ <- 1 until tree.depth) { dut.io.out.valid.expect(false.B); dut.clock.step() }
        for (i <- ids) {
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.expect(i.U)
          if (i % 7 == 1) {
            dut.io.out.ready.poke(false.B)
            dut.clock.step(3)
            dut.io.out.valid.expect(true.B)
            dut.io.out.bits.expect(i.U)
          }
          dut.io.out.ready.poke(true.B)
          dut.clock.step()
        }
        dut.io.out.valid.expect(false.B)
      }
    }
  }

  it should "route split RAM returns through full-slot retirement and refill" in {
    import chisel3.{assert => _, _}
    import chiseltest._
    // A wide word forces two distribution levels at a small simulation size.
    val p = 8
    val plan = MemoryPipelining.plan(true, p, p, 4, 65, 512)
    assert(plan.ramResponse.levels == Vector(2, 16))
    assert(!plan.registerReadAdmission)
    test(new BankedReadEngine(ActivationBanking(65, p), p, 512, 4, 8, false, plan, true))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.running.poke(true.B)
      dut.io.acceptEnabled.poke(true.B)
      dut.io.sourceIsB.poke(false.B)
      var pending = Vector.fill[Option[Int]](p)(None)
      var sent, received, issues, simultaneous = 0
      def address(n: Int, lane: Int): Int = if (n % 2 == 0) n else (n + lane * p) % 64
      def data(a: Int): BigInt = (BigInt(a + 1) << 490) + a
      for (i <- 0 until p) {
        dut.io.read.bits.enable(i).poke(true.B)
        dut.io.read.bits.laneValid(i).poke(true.B)
        dut.io.read.bits.padding(i).poke(0.S)
      }
      for (cycle <- 0 until 256 if received < 12) {
        dut.io.read.valid.poke((sent < 12).B)
        dut.io.read.bits.tag.poke(sent.U)
        val ready = cycle >= 24 && cycle % 7 != 0
        dut.io.response.ready.poke(ready.B)
        for (i <- 0 until p) {
          dut.io.read.bits.address(i).poke(address(sent, i).U)
          dut.io.validFromA(i).poke(pending(i).isDefined.B)
          pending(i).foreach(a => dut.io.dataFromA(i).poke(data(a).S))
        }
        val retiring = dut.io.response.valid.peek().litToBoolean
        if (retiring) {
          dut.io.response.bits.tag.expect(received.U)
          for (i <- 0 until p) dut.io.response.bits.data(i).expect(data(address(received, i)).S)
        }
        dut.io.count.expect((sent - received).U)
        if (sent - received == 4) {
          dut.io.read.ready.expect((retiring && ready).B)
          if (retiring && ready && sent < 12) simultaneous += 1
        }
        if (sent < 12 && dut.io.read.ready.peek().litToBoolean) sent += 1
        if (retiring && ready) received += 1
        pending = Vector.tabulate(p)(i => Option.when(dut.io.readEnable(i).peek().litToBoolean)(
          dut.io.address(i).peek().litValue.toInt))
        issues += pending.count(_.nonEmpty)
        dut.clock.step()
      }
      assert(simultaneous > 0 && received == 12 && issues == 6 * (p + 1))
      dut.io.count.expect(0.U)
    }
  }

  it should "elaborate exactly the candidate boundaries selected by the planner" in {
    import chisel3.stage.ChiselStage
    val root = java.nio.file.Files.createTempDirectory("memory-structure-")
    for ((lanes, slots, dual) <- Seq((1, 4, false), (2, 2, false), (4, 4, false),
      (16, 4, false), (16, 8, false), (32, 4, false), (2, 4, true), (8, 4, true),
      (16, 4, true), (32, 4, true)); enable <- Seq(false, true); capacity <- Seq(17, 25088)) {
      val banks = if (dual) lanes / 2 else lanes
      val selected = MemoryPipelining.plan(enable, lanes, banks, slots, capacity)
      val circuit = (new ChiselStage).emitChirrtl(config.Verification.withEnabled(false) {
        new BankedActivationMemory(capacity, lanes, 8, slots, dualPortActivation=dual, pipelining=enable)
      }, Array("--target-dir", s"$root/p$lanes-s$slots-dual$dual-enabled$enable-capacity$capacity"))
      val candidates = "(?m)^\\s*reg valid(?:_[0-9]+)? :".r.findAllIn(circuit).size
      assert(candidates == (if (selected.registerEligibility) lanes * slots else 0),
        s"Emitted candidate register count disagrees with $selected")
      assert(circuit.contains("reg commandValid :") == selected.registerWriteCommand)
      assert(circuit.contains("reg deliveryValid :") == selected.registerResponse)
      val writeCandidates = "(?m)^\\s*reg writeCandidateValid(?:_[0-9]+)? :".r.findAllIn(circuit).size
      assert(writeCandidates == (if (selected.registerWriteEligibility) lanes * slots else 0))
      assert(circuit.contains("reg unissued :") == selected.registerWriteEligibility)
      assert(circuit.contains("reg commandFinal :") == selected.registerWriteCompletion)
      assert(circuit.contains("reg classified :") == selected.registerReadClassification)
      assert(circuit.contains("reg readPortEligible :") == selected.registerReadPortEligibility)
      assert(circuit.contains("responseCaptureValid") == selected.registerRamResponse)
      assert(circuit.contains("responseCaptureData") == selected.registerRamResponse)
      assert(circuit.contains("reg readInitialized :") == selected.registerReadInitialization)
    }
  }

}
