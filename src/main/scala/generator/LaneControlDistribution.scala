package generator

import chisel3._
import chisel3.experimental.{ChiselAnnotation, annotate}
import firrtl.AttributeAnnotation

/** Stage reset cancels the shared request/packet owners immediately. Each lane
  * group then receives a synchronous local reset and equally delayed start.
  * No work can escape the shared owners during that one-clock reset interval.
  */
object LaneControlDistribution {
  // Preserve only small control roots whose identical copies would otherwise
  // merge into a single high-fanout register across the entire lane array.
  private[generator] def preserve(signal: Bool): Unit =
    annotate(new ChiselAnnotation { override def toFirrtl: AttributeAnnotation =
      AttributeAnnotation(signal.toTarget, "dont_touch = \"yes\"") })

  case class Control(reset: Bool, start: Bool)
  def apply(ids: Seq[Int], requested: Int, enable: Boolean, start: Bool): Map[Int, Control] = {
    val plan = config.MemoryPipelining.architecturalPlan(enable, requested, Seq(ids.size))
    if (plan.controlGroupSize == 0) ids.map(_ -> Control(Module.reset.asBool, start)).toMap
    else ids.groupBy(_ / plan.controlGroupSize).toSeq.sortBy(_._1).flatMap { case (group, lanes) =>
      val active = RegNext(true.B, false.B).suggestName(s"laneGroupActive_$group")
      val launch = RegNext(start, false.B).suggestName(s"laneGroupStart_$group")
      Seq(active, launch).foreach(preserve)
      lanes.map(_ -> Control(!active, launch))
    }.toMap
  }
}
