package generator

import chisel3._
import chisel3.util.Mux1H
import interfaces.TensorStreamIO
import model.RequantizeNode
import operators.{RequantizeFormat, SharedRequantize}

/** Stream index locates the node inside its stage. Ordinal counts only
  * requantizers, so a preceding view or activation does not change ownership.
  */
case class RequantizeSite(stage: Int, lane: Int, index: Int, ordinal: Int, format: RequantizeFormat)

object RequantizeSharing {
  def groups(stages: Seq[StagePlan], parallelism: Int): Seq[Seq[RequantizeSite]] = {
    val sites = stages.flatMap { stage =>
      val nodes = stage.streamNodes.zipWithIndex.collect {
        case (PlannedNode(node: RequantizeNode, input, output), index) =>
          index -> RequantizeFormat(input.bitWidth, output.bitWidth, node.requantization.scale,
            node.output.zeroPoint, node.inputZeroPoint)
      }
      for {
        lane <- BankedStageScheduler.activeLaneIds(stage, parallelism)
        ((index, format), ordinal) <- nodes.zipWithIndex
      } yield RequantizeSite(stage.index, lane, index, ordinal, format)
    }
    // A single user keeps its local constant multiplier and needs no routing.
    sites.groupBy(s => (s.lane, s.ordinal)).toSeq.sortBy(_._1).map(_._2).filter(_.size > 1)
  }

  def ports(sites: Seq[RequantizeSite]): Map[RequantizeSite, TensorStreamIO] =
    sites.map { site =>
      val port = IO(Flipped(new TensorStreamIO(1, site.format.inputWidth, site.format.outputWidth)))
      port.suggestName(s"requant_${site.lane}_${site.ordinal}")
      site -> port
    }.toMap

  def connect(group: Seq[RequantizeSite], ports: Map[RequantizeSite, TensorStreamIO],
              fractionalBits: Int, stageIndex: UInt, start: Bool, finish: Bool,
              pipelining: Boolean): SharedRequantize = {
    val core = Module(new SharedRequantize(group.map(_.format), fractionalBits))
    core.suggestName(s"sharedRequant_${group.head.lane}_${group.head.ordinal}")
    val clients = group.map(ports)
    val owners = group.zipWithIndex.map { case (site, i) =>
      val launch = start && stageIndex === site.stage.U
      core.launch.get(i) := launch
      val active = RegInit(false.B)
      when(launch) { active := true.B }
      when(finish) { active := false.B }
      active
    }
    val in = core.io.in
    // Buffer the narrow, saturated packet once per shared pipeline. The
    // selected client's ready mux no longer drives Conv replay combinationally.
    val out = if (pipelining) stream.TensorStream.skid(core.io.out) else core.io.out
    in.valid := Mux1H(owners, clients.map(_.in.valid))
    in.bits.data(0) := Mux1H(owners, clients.map(_.in.bits.data(0).pad(in.bits.data(0).getWidth)))
    in.bits.laneValid(0) := Mux1H(owners, clients.map(_.in.bits.laneValid(0)))
    in.bits.last := Mux1H(owners, clients.map(_.in.bits.last))
    out.ready := Mux1H(owners, clients.map(_.out.ready))
    for ((port, active) <- clients.zip(owners)) {
      port.in.ready := active && in.ready
      port.out.valid := active && out.valid
      port.out.bits := out.bits
    }
    when(finish) {
      assert(!in.valid && !core.busy && !out.valid, "Stage finished with pending requantization")
    }
    core
  }
}
