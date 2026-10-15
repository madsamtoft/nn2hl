package generator

/** Elaboration/reference descriptions only: no lane controller or P>1 hardware.
  * A lane owns complete output reductions, never a fraction of a Conv/Linear sum.
  */
case class LaneWork(firstOutput: Int, outputStride: Int, outputs: Int) {
  require(firstOutput >= 0 && outputStride > 0 && outputs >= 0)
  require(outputs == 0 || BigInt(firstOutput) + BigInt(outputs - 1) * outputStride < Int.MaxValue)
  def result(ordinal: Int, destinationAddress: Int): LaneOutput = {
    require(ordinal >= 0 && ordinal < outputs)
    LaneOutput(firstOutput + ordinal * outputStride, destinationAddress, ordinal == outputs - 1)
  }
}

/** Keep this identity/address beside the scalar chain in an ordered queue.
  * laneLast belongs to this assignment; it is not the global tensor last flag.
  */
case class LaneOutput(logicalOutput: Int, destinationAddress: Int, laneLast: Boolean) {
  require(logicalOutput >= 0 && destinationAddress >= 0)
}

/** Accepted activation/parameter transactions not yet delivered or canceled. */
case class LaneOutstanding(activations: Int = 0, parameters: Int = 0) {
  require(activations >= 0 && parameters >= 0)
  def empty: Boolean = activations == 0 && parameters == 0
}

/** Enqueue transfers ownership to the write path; commit acknowledges the RAM
  * write. Empty assignments drain without injecting dummy scalar operands.
  * These snapshots describe the future barrier, not the current executor state.
  */
case class LaneCompletion(expectedOutputs: Int, enqueued: Int, committed: Int,
                          chainDrained: Boolean, outstanding: LaneOutstanding = LaneOutstanding()) {
  require(expectedOutputs >= 0 && committed >= 0 && committed <= enqueued && enqueued <= expectedOutputs)
  def drained: Boolean = chainDrained && outstanding.empty && committed == expectedOutputs
}

object LaneCompletion {
  /** Buffer ownership changes only after every lane reaches this barrier. */
  def stageComplete(lanes: Seq[LaneCompletion]): Boolean = {
    require(lanes.nonEmpty)
    lanes.forall(_.drained)
  }
}
