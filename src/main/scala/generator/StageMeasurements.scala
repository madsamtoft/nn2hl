package generator

import chisel3._
import chisel3.util._
import config.Verification
import interfaces.ExecutionStatus

/** Simulation diagnostics only; no counters or ports in production hardware. */
object StageMeasurements {
  def delivery(status: ExecutionStatus, p: Int, logicalReads: UInt, padding: UInt,
               activationWait: UInt, resultWait: UInt): Unit = if (Verification.enabled) {
    val active = RegInit(false.B)
    val events = Seq(logicalReads, padding, activationWait, resultWait)
    val totals = RegInit(VecInit(Seq.fill(events.size)(0.U(64.W))))
    when(status.stageStarted) { active := true.B; totals.foreach(_ := 0.U) }
      .elsewhen(active) { for(i <- events.indices) totals(i) := totals(i) + events(i) }
    when(status.stageFinished) {
      active := false.B
      printf(p"DELIVERY-MEASURE P=${p.U} stage=${status.stage} enabled=${totals(0) + events(0)} padding=${totals(1) + events(1)} activation_lane_waits=${totals(2) + events(2)} result_lane_waits=${totals(3) + events(3)}\n")
    }
  }
  def parameters(status: ExecutionStatus, p: Int, traffic: ConvParameterTraffic): Unit = if (Verification.enabled) {
    val active = RegInit(false.B)
    val events = Seq(traffic.weights, traffic.biases, traffic.broadcasts, traffic.waits)
    val totals = RegInit(VecInit(Seq.fill(events.size)(0.U(64.W))))
    when(status.stageStarted) {
      active := true.B; totals.foreach(_ := 0.U)
    }.elsewhen(active) {
      for(i <- events.indices) totals(i) := totals(i) + events(i)
    }
    when(status.stageFinished) {
      active := false.B
      printf(p"PARAMETER-MEASURE P=${p.U} stage=${status.stage} weights=${totals(0) + events(0)} biases=${totals(1) + events(1)} broadcasts=${totals(2) + events(2)} lane_waits=${totals(3) + events(3)}\n")
    }
  }
  def report(status: ExecutionStatus, p: Int, inputs: Seq[Bool], outputs: Seq[Bool],
             reads: UInt, readStall: Bool, writeStall: Bool, conflict: Bool): Unit = if (Verification.enabled) {
    val cycles = RegInit(0.U(64.W))
    val active = RegInit(false.B)
    val physical = RegInit(0.U(64.W))
    val readWait = RegInit(0.U(64.W))
    val writeWait = RegInit(0.U(64.W))
    val conflicts = RegInit(0.U(64.W))
    val accepted = RegInit(VecInit(Seq.fill(inputs.size)(0.U(64.W))))
    val produced = RegInit(VecInit(Seq.fill(outputs.size)(0.U(64.W))))
    when(status.stageStarted) {
      active := true.B; cycles := 0.U; physical := 0.U
      readWait := 0.U; writeWait := 0.U; conflicts := 0.U
      accepted.foreach(_ := 0.U); produced.foreach(_ := 0.U)
    }.elsewhen(active) {
      cycles := cycles + 1.U
      physical := physical + reads
      readWait := readWait + readStall.asUInt
      writeWait := writeWait + writeStall.asUInt
      conflicts := conflicts + conflict.asUInt
      for(l <- inputs.indices) accepted(l) := accepted(l) + inputs(l).asUInt
      for(l <- outputs.indices) produced(l) := produced(l) + outputs(l).asUInt
    }
    when(status.stageFinished) {
      active := false.B
      printf(p"STAGE-MEASURE P=${p.U} stage=${status.stage} cycles=${cycles + 1.U} reads=${physical + reads} read_stalls=${readWait + readStall.asUInt} write_stalls=${writeWait + writeStall.asUInt} activation_conflicts=${conflicts + conflict.asUInt}\n")
      for(l <- inputs.indices)
        printf(p"LANE-MEASURE P=${p.U} stage=${status.stage} lane=${l.U} inputs=${accepted(l) + inputs(l).asUInt} outputs=${produced(l) + outputs(l).asUInt}\n")
    }
  }
}
