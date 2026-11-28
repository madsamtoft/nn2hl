package generator

import chisel3._
import chisel3.experimental.{ChiselAnnotation, annotate}
import firrtl.AttributeAnnotation

/** Stage reset cancels the shared request/packet owners immediately. Each lane
  * group then receives a synchronous local reset and equally delayed start.
  * No work can escape the shared owners during that one-clock reset interval.
  */
object LaneControlDistribution {
  case class Control(reset: Bool, start: Bool)
  def apply(ids: Seq[Int], requested: Int, enable: Boolean, start: Bool): Map[Int, Control] = {
    val plan = config.MemoryPipelining.architecturalPlan(enable, requested, Seq(ids.size))
    if (plan.controlGroupSize == 0) ids.map(_ -> Control(Module.reset.asBool, start)).toMap
    else ids.groupBy(_ / plan.controlGroupSize).toSeq.sortBy(_._1).flatMap { case (group, lanes) =>
      val active = RegNext(true.B, false.B).suggestName(s"laneGroupActive_$group")
      val launch = RegNext(start, false.B).suggestName(s"laneGroupStart_$group")
      // Preserve only these tiny distribution roots. Identical reset/start
      // flops would otherwise merge, recreating the flat global control net.
      Seq(active, launch).foreach { signal =>
        annotate(new ChiselAnnotation { override def toFirrtl: AttributeAnnotation =
          AttributeAnnotation(signal.toTarget, "dont_touch = \"yes\"") })
      }
      lanes.map(_ -> Control(!active, launch))
    }.toMap
  }
}
