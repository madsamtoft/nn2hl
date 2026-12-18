package memory

import config.MemoryPipelining
import org.scalatest.flatspec.AnyFlatSpec

class MemoryPipeliningSpec extends AnyFlatSpec {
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
    assert(MemoryPipelining.replayPlan(true, 32, 288, 8).latency == 1)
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
    assert(selected.additionalReadLatency == 5 && selected.additionalWriteLatency == 2)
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
  it should "elaborate exactly the candidate boundaries selected by the planner" in {
    import chisel3.stage.ChiselStage
    for ((lanes, slots, dual) <- Seq((1, 4, false), (2, 2, false), (4, 4, false),
      (16, 4, false), (16, 8, false), (32, 4, false), (2, 4, true), (8, 4, true),
      (16, 4, true), (32, 4, true)); enable <- Seq(false, true); capacity <- Seq(17, 25088)) {
      val banks = if (dual) lanes / 2 else lanes
      val selected = MemoryPipelining.plan(enable, lanes, banks, slots, capacity)
      val circuit = (new ChiselStage).emitChirrtl(config.Verification.withEnabled(false) {
        new BankedActivationMemory(capacity, lanes, 8, slots, dualPortActivation=dual, pipelining=enable)
      }, Array("--target-dir", s"build/automatic-pipelining-v11-structure/p$lanes-s$slots-dual$dual-enabled$enable-capacity$capacity"))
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
      assert(circuit.contains("reg responseCaptureValid :") == selected.registerRamResponse)
      assert(circuit.contains("reg responseCaptureData :") == selected.registerRamResponse)
      assert(circuit.contains("reg readInitialized :") == selected.registerReadInitialization)
    }
  }

}
