package memory

import config.MemoryPipelining
import org.scalatest.flatspec.AnyFlatSpec

class MemoryPipeliningSpec extends AnyFlatSpec {
  behavior of "structural memory pipeline selection"
  it should "select only the implemented transaction boundary using fabric geometry" in {
    for (lanes <- Seq(1, 2, 4, 8, 16, 32); slots <- Seq(1, 2, 4, 8); capacity <- Seq(1, 17, 4096)) {
      for (banks <- Seq(lanes, (lanes / 2) max 1).distinct) {
        val disabled = MemoryPipelining.plan(false, lanes, banks, slots, capacity)
        val enabled = MemoryPipelining.plan(true, lanes, banks, slots, capacity)
        assert(disabled.depth == 0)
        assert(enabled.estimatedLevels == disabled.estimatedLevels)
        assert(enabled.depth == (if (banks > 1 && slots > 1 && enabled.estimatedLevels > 6) 1 else 0))
      }
    }
    assert(MemoryPipelining.plan(true, 2, 1, 4, 17).depth == 0)
    assert(MemoryPipelining.plan(true, 2, 1, 8, 17).depth == 0)
    // Same lanes, different arbitration fan-in: selection is not a P threshold.
    assert(MemoryPipelining.plan(true, 2, 2, 2, 17).depth == 0)
    assert(MemoryPipelining.plan(true, 2, 2, 4, 17).depth == 1)
  }
  it should "elaborate exactly the candidate boundaries selected by the planner" in {
    import chisel3.stage.ChiselStage
    for ((lanes, slots, dual) <- Seq((1, 4, false), (2, 2, false), (4, 4, false),
      (16, 4, false), (32, 4, false), (2, 4, true), (8, 4, true)); enable <- Seq(false, true)) {
      val banks = if (dual) lanes / 2 else lanes
      val selected = MemoryPipelining.plan(enable, lanes, banks, slots, 17)
      val circuit = (new ChiselStage).emitChirrtl(config.Verification.withEnabled(false) {
        new BankedActivationMemory(17, lanes, 8, slots, dualPortActivation=dual, pipelining=enable)
      }, Array("--target-dir", s"build/automatic-memory-pipeline/structure/p$lanes-s$slots-dual$dual-enabled$enable"))
      val candidates = "(?m)^\\s*reg valid(?:_[0-9]+)? :".r.findAllIn(circuit).size
      assert(candidates == (if (selected.registerEligibility) lanes * slots else 0),
        s"Emitted candidate register count disagrees with $selected")
    }
  }

}
