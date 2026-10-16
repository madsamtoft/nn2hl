package generator

import chisel3._
import chisel3.util._
import config.Verification
import interfaces.ExecutionStatus

/** Simulation diagnostics only; no counters or ports in production hardware. */
object StageMeasurements {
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
