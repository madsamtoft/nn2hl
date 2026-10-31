package config

/** Structural estimates, not predictions of physical slack. Version whenever
  * selection rules or transaction boundaries change. Only one registered
  * pattern is implemented initially; no unverified deeper variants are chosen.
  */
object MemoryPipelining {
  val version = 2
  def enabled: Boolean = sys.props.getOrElse("nn2hl.pipelining", "0") match {
    case "0" => false
    case "1" => true
    case value => throw new IllegalArgumentException(s"nn2hl.pipelining must be 0 or 1: $value")
  }
  case class Plan(registerEligibility: Boolean, estimatedLevels: Int) {
    def depth: Int = if (registerEligibility) 1 else 0
    override def toString: String =
      s"automatic-memory-pipeline-v$version depth=$depth additional-read-latency=$depth bank-eligibility=${if (registerEligibility) "registered" else "unchanged"} circular-arbitration=unchanged physical-issue=unchanged estimated-selection-levels=$estimatedLevels"
  }
  private def bits(n: Int): Int = if (n <= 1) 0 else 32 - Integer.numberOfLeadingZeros(n - 1)
  def plan(enable: Boolean, lanes: Int, banks: Int, slots: Int, capacity: Int): Plan = {
    // Bank decode, lane priority/address mux, circular priority and slot mux.
    // A six-level budget motivates splitting two cascaded selection networks.
    // Dual-port lane halves are statically disjoint; each port sees B lanes.
    val laneLevels = bits(banks)
    val slotLevels = bits(slots)
    val decode = if (banks > 1 && capacity > 1) 1 else 0
    val levels = decode + 2 * laneLevels + 2 * slotLevels + (if (slots > 1) 1 else 0)
    Plan(enable && laneLevels > 0 && slots > 1 && levels > 6, levels)
  }
  /** Board sidecar uses the same planner and execution geometry as the fabric. */
  def metadata(parallelism: Int, capacity: Int, dual: Boolean): String = {
    val banks = if (dual) parallelism / 2 else parallelism
    val selected = if (parallelism == 1) Plan(false, 0) else plan(enabled, parallelism, banks, 4, capacity)
    val boundaries = if (selected.registerEligibility) "[\"bank-eligibility\"]" else "[]"
    s"""{"version":$version,"enabled":$enabled,"lanes":$parallelism,"banks":$banks,"slots":${if (parallelism == 1) 0 else 4},"capacity":$capacity,"depth":${selected.depth},"additional_read_latency":${selected.depth},"boundaries":$boundaries,"estimated_levels":${selected.estimatedLevels}}"""
  }

}
