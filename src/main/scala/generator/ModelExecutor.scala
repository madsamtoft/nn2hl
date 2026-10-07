package generator

import chisel3._
import chisel3.util._
import interfaces._
import memory.TensorMemory
import control.{PipelineControl, Sequential}
import model.QuantizedModel
import config.Verification

/** Sequential stage scheduler sharing exactly two banked activation tensor memories. */
class ModelExecutor(model: QuantizedModel, parallelism: Int) extends Module {
  require(parallelism > 0)
  val plan: ExecutionPlan = ExecutionPlan.build(model)
  val io = IO(new ModelExecutionIO(parallelism, plan.input.bitWidth, plan.output.bitWidth, plan.stages.size))
  private val load :: launch :: execute :: launchDrain :: drain :: Nil = Enum(5)
  private val state = RegInit(load)
  private val stageIndex = RegInit(0.U(math.max(1, log2Ceil(plan.stages.size max 1)).W))
  private val sourceIsB = RegInit(false.B)
  private val countWidth = math.max(1, log2Ceil(plan.capacity + 1))
  private val lengthA = if (Verification.enabled) Some(RegInit(plan.input.elements.U(countWidth.W))) else None
  private val lengthB = if (Verification.enabled) Some(RegInit(plan.capacity.U(countWidth.W))) else None

  val memoryA = Module(new TensorMemory(plan.capacity, parallelism, plan.storageWidth, readAfterFull = true))
  val memoryB = Module(new TensorMemory(plan.capacity, parallelism, plan.storageWidth, readAfterFull = true))
  memoryA.io.length.foreach(_ := lengthA.get)
  memoryB.io.length.foreach(_ := lengthB.get)
  private val pipeline = Module(new PipelineControl(plan.stages.map(_.accessPattern) :+ Sequential(plan.output.shape), parallelism, plan.capacity, plan.storageWidth))
  pipeline.io.start := state === launch || state === launchDrain
  pipeline.io.selection := Mux(state === launchDrain, plan.stages.size.U, stageIndex)
  pipeline.io.sourceIsB := sourceIsB
  private val memorySource = pipeline.io.memory
  // The memory mux uses the controller's latched ownership, never live operator state.
  private val readIsB = pipeline.io.activeSourceIsB
  private val destination = Wire(new TensorStreamPort(parallelism, plan.storageWidth))
  memorySource.ready := Mux(readIsB, memoryB.io.read.ready, memoryA.io.read.ready)
  memorySource.data := Mux(readIsB, memoryB.io.read.data, memoryA.io.read.data)
  memorySource.dataValid := Mux(readIsB, memoryB.io.read.dataValid, memoryA.io.read.dataValid)
  pipeline.io.out.ready := false.B
  destination.valid := false.B
  destination.bits := 0.U.asTypeOf(destination.bits)
  destination.ready := Mux(readIsB, memoryA.io.write.ready, memoryB.io.write.ready)

  for ((memory, index) <- Seq(memoryA, memoryB).zipWithIndex) {
    val selected = readIsB === (index == 1).B
    memory.io.clear := false.B
    memory.io.read.request := memorySource.request && selected
    memory.io.read.address := memorySource.address
    memory.io.read.enable := memorySource.enable
    // Scheduler owns tensor lifetimes; operator release never recycles shared storage early.
    memory.io.read.release := false.B
    memory.io.write.valid := destination.valid && !selected
    memory.io.write.bits := destination.bits
  }

  io.in.ready := state === load && memoryA.io.write.ready
  when(state === load) {
    memoryA.io.write.valid := io.in.valid
    memoryA.io.write.bits.laneValid := io.in.bits.laneValid
    memoryA.io.write.bits.last := io.in.bits.last
    for (lane <- 0 until parallelism) { memoryA.io.write.bits.data(lane) := io.in.bits.data(lane) }
    when(io.in.fire && io.in.bits.last) {
      if (plan.stages.isEmpty) { state := launchDrain } else { state := launch }
    }
  }

  private val stageDone = WireDefault(false.B)
  private val stages = plan.stages.map { entry =>
    val stage = Module(new ExecutionStage(model, entry, parallelism))
    stage.suggestName(s"stage_${entry.index}")
    val selected = stageIndex === entry.index.U
    val running = state === execute && pipeline.io.activeSelection === entry.index.U
    stage.io.control.start := state === launch && selected
    stage.io.in.valid := pipeline.io.out.valid && running
    stage.io.in.bits.first := pipeline.io.out.bits.first
    stage.io.in.bits.endGroup := pipeline.io.out.bits.endGroup
    stage.io.in.bits.last := pipeline.io.out.bits.last
    stage.io.in.bits.laneValid := pipeline.io.out.bits.laneValid
    for (lane <- 0 until parallelism) { stage.io.in.bits.data(lane) := pipeline.io.out.bits.data(lane) }
    stage.io.out.ready := destination.ready && running
    when(state === launch && selected) {
      when(sourceIsB) {
        lengthA.foreach(_ := entry.output.elements.U)
      }.otherwise {
        lengthB.foreach(_ := entry.output.elements.U)
      }
    }
    (stage, running)
  }
  if (stages.nonEmpty) {
    assert(PopCount(VecInit(stages.map { case (stage, _) => stage.io.control.busy })) <= 1.U,
      "Only one execution stage may be active")
    pipeline.io.out.ready := Mux1H(stages.map { case (stage, selected) => selected -> stage.io.in.ready })
    destination.valid := Mux1H(stages.map { case (stage, selected) => selected -> stage.io.out.valid })
    destination.bits := Mux1H(stages.map { case (stage, selected) =>
      val beat = Wire(new TensorBeat(parallelism, plan.storageWidth))
      beat.laneValid := stage.io.out.bits.laneValid
      beat.last := stage.io.out.bits.last
      for (lane <- 0 until parallelism) { beat.data(lane) := stage.io.out.bits.data(lane) }
      selected -> beat
    })
    stageDone := Mux1H(stages.map { case (stage, selected) => selected -> stage.io.control.done })
  }

  when(state === launch) {
    assert(!pipeline.io.busy, "Cannot launch a stage with an outstanding tensor read")
    memoryA.io.clear := sourceIsB
    memoryB.io.clear := !sourceIsB
    state := execute
  }
  when(state === execute && stageDone) {
    assert(destination.fire && destination.bits.last, "Stage completion must commit the final destination beat")
    assert(!pipeline.io.busy, "Cannot switch tensor ownership before reads complete")
    sourceIsB := !sourceIsB
    if (plan.stages.nonEmpty) {
      when(stageIndex === (plan.stages.size - 1).U) { state := launchDrain }.otherwise {
        stageIndex := stageIndex + 1.U
        state := launch
      }
    }
  }

  when(state === launchDrain) {
    assert(!pipeline.io.busy, "Cannot drain with an outstanding traversal")
    state := drain
  }
  io.out.valid := pipeline.io.out.valid && state === drain
  io.out.bits.data := pipeline.io.out.bits.data
  io.out.bits.laneValid := pipeline.io.out.bits.laneValid
  io.out.bits.last := pipeline.io.out.bits.last
  when(state === drain) { pipeline.io.out.ready := io.out.ready }
  private val finished = io.out.fire && io.out.bits.last
  when(finished) {
    assert(pipeline.io.done, "Final output must consume the last buffered traversal beat")
    memoryA.io.clear := true.B
    memoryB.io.clear := true.B
    lengthA.foreach(_ := plan.input.elements.U)
    lengthB.foreach(_ := plan.capacity.U)
    sourceIsB := false.B
    stageIndex := 0.U
    state := load
  }
  io.status.busy := state =/= load || memoryA.io.written =/= 0.U
  io.status.done := RegNext(finished, false.B)
  io.status.stage := stageIndex
  io.status.sourceIsB := sourceIsB
  io.status.stageStarted := state === launch
  io.status.stageFinished := state === execute && stageDone
  StreamChecks.assertStable(io.out)
}
