package memory

import chisel3._
import chisel3.util._
import chisel3.experimental.{ChiselAnnotation, annotate}
import config.MemoryPipelining.Network
import firrtl.AttributeAnnotation

/** Registered inner levels. The boundary owner implements the last register,
  * including its enable, invalidation and any payload-dependent side effects.
  */
object PipelineNetwork {
  def preserve[T <: Data](signal: T): T = {
    dontTouch(signal)
    annotate(new ChiselAnnotation { override def toFirrtl: AttributeAnnotation =
      AttributeAnnotation(signal.toTarget, "dont_touch = \"yes\"") })
    signal
  }

  // Every branch is a contiguous range in the original priority order.
  // multiple reports whether another winner remains after this one commits.
  case class Choice(valid: Bool, payload: UInt, multiple: Bool = false.B)
  def priority(plan: Network, leaves: Seq[Choice]): Choice = {
    require(plan.inputs == leaves.size && plan.active)
    def winner(group: Seq[Choice]): Choice = {
      if (group.size == 1) group.head
      else {
        val (left, right) = group.splitAt(group.size / 2)
        val a = winner(left)
        val b = winner(right)
        Choice(a.valid || b.valid, Mux(a.valid, a.payload, b.payload),
          a.multiple || b.multiple || (a.valid && b.valid))
      }
    }
    val finalists = plan.levels.init.foldLeft(leaves) { (nodes, count) =>
      val partial = nodes.grouped(plan.radix).map { group =>
        val best = winner(group)
        Choice(RegNext(best.valid, false.B), RegNext(best.payload), RegNext(best.multiple))
      }.toVector
      require(partial.size == count)
      partial
    }
    winner(finalists)
  }

  /** Ordered read streams. Each group presents its first remaining word.
    * Taking one winner advances just its path, so a hot bank can issue every
    * cycle. The leaves contain one representative per distinct address.
    */
  def readPriority(plan: Network, leaves: Seq[Choice], prepare: Bool, consume: Bool,
                   clear: Bool): (Choice, Bool) = {
    require(plan.inputs == leaves.size && plan.depth > 1)
    case class Source(choice: Choice, take: Bool)
    def select(group: Seq[Choice], flags: UInt): Choice = {
      val chosen = flags & ~(flags - 1.U)
      Choice(flags.orR, Mux1H(chosen.asBools, group.map(_.payload)))
    }
    def merge(sources: Seq[Source], fill: Bool, sizes: Seq[Int]): (Choice, Bool) = {
      val capture = fill || consume
      def arbitrate(group: Seq[Source], advance: Bool): Choice = {
        val flags = VecInit(group.map(_.choice.valid)).asUInt
        val chosen = flags & ~(flags - 1.U)
        group.zipWithIndex.foreach { case (s, i) => s.take := advance && chosen(i) }
        select(group.map(_.choice), flags)
      }
      if (sizes.size == 1) (arbitrate(sources, capture), capture)
      else {
        val parents = sources.grouped(plan.radix).map { group =>
          val take = Wire(Bool())
          val update = fill || take
          val winner = arbitrate(group, update)
          Source(Choice(RegEnable(winner.valid, false.B, update), RegEnable(winner.payload, update)), take)
        }.toVector
        require(parents.size == sizes.head)
        merge(parents, RegNext(fill && !clear, false.B), sizes.tail)
      }
    }
    val groups = leaves.grouped(plan.radix).map { group =>
      val take = Wire(Bool())
      val rest = Reg(UInt(group.size.W))
      val flags = Mux(prepare, VecInit(group.map(_.valid)).asUInt, rest)
      val update = prepare || take
      val winner = select(group, flags)
      when(update) { rest := flags & (flags - 1.U) }
      Source(Choice(RegEnable(winner.valid, false.B, update), RegEnable(winner.payload, update)), take)
    }.toVector
    merge(groups, RegNext(prepare && !clear, false.B), plan.levels.tail)
  }

  /** For stable, slot-owned inputs. Clear every partial on reuse, including
    * when a new packet takes the retiring slot on the same edge.
    */
  def partialAnd(plan: Network, leaves: Seq[Bool], clear: Bool): Seq[Bool] =
    plan.levels.dropRight(1).foldLeft(leaves) { (nodes, count) =>
      val partial = nodes.grouped(plan.radix).map { group =>
        RegNext(!clear && VecInit(group).asUInt.andR, false.B)
      }.toVector
      require(partial.size == count)
      partial
    }

  def delay(token: Bool, clocks: Int, clear: Bool): Bool =
    (0 until clocks).foldLeft(token)((value, _) => RegNext(value && !clear, false.B))

  /** Parent numbering matches distribution.levels even for a short last group. */
  def distribute[T](plan: Network, root: T)(branch: (T, Int, Int) => T): Seq[T] =
    plan.levels.zipWithIndex.foldLeft(Seq(root)) { case (parents, (count, level)) =>
      Vector.tabulate(count)(i => branch(parents(i / plan.radix), level, i))
    }
}
