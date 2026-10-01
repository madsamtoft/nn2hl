package generator

import chisel3._
import chisel3.util._
import interfaces._
import memory.{TensorMemory, TensorReader, TensorReadRequestRegister}
import model.QuantizedModel

/** Sequential stage scheduler sharing exactly two banked activation tensor memories. */
class ModelExecutor(model: QuantizedModel, parallelism: Int) extends Module {
  require(parallelism > 0)
  val plan: ExecutionPlan = ExecutionPlan.build(model)
  val io = IO(new ModelExecutionIO(parallelism, plan.input.bitWidth, plan.output.bitWidth, plan.stages.size))
  private val load :: launch :: execute :: drain :: Nil = Enum(4)
  private val state = RegInit(load)
  private val stageIndex = RegInit(0.U(math.max(1, log2Ceil(plan.stages.size max 1)).W))
  private val sourceIsB = RegInit(false.B)
  private val countWidth = math.max(1, log2Ceil(plan.capacity + 1))
  private val lengthA = RegInit(plan.input.elements.U(countWidth.W))
  private val lengthB = RegInit(plan.capacity.U(countWidth.W))

  val memoryA = Module(new TensorMemory(plan.capacity, parallelism, plan.storageWidth))
  val memoryB = Module(new TensorMemory(plan.capacity, parallelism, plan.storageWidth))
  memoryA.io.length := lengthA
  memoryB.io.length := lengthB
  private val source = Wire(new TensorReadPort(parallelism, plan.capacity, plan.storageWidth))
  // One request register shared by all stages and the final reader. It sits
  // AFTER consumer selection and BEFORE either memory's bank arbitration.
  // Capture is not acceptance: source.fire and the memory's read.fire coincide.
  private val readRequest = Module(new TensorReadRequestRegister(parallelism, plan.capacity, plan.storageWidth))
  readRequest.io.in <> source
  private val memorySource = readRequest.io.out
  private val destination = Wire(new TensorStreamPort(parallelism, plan.storageWidth))
  source.request := false.B
  source.address := 0.U.asTypeOf(source.address)
  source.enable := 0.U.asTypeOf(source.enable)
  source.release := false.B
  memorySource.ready := Mux(sourceIsB, memoryB.io.read.ready, memoryA.io.read.ready)
  memorySource.data := Mux(sourceIsB, memoryB.io.read.data, memoryA.io.read.data)
  memorySource.dataValid := Mux(sourceIsB, memoryB.io.read.dataValid, memoryA.io.read.dataValid)
  destination.valid := false.B
  destination.bits := 0.U.asTypeOf(destination.bits)
  destination.ready := Mux(sourceIsB, memoryA.io.write.ready, memoryB.io.write.ready)

  for ((memory, index) <- Seq(memoryA, memoryB).zipWithIndex) {
    val selected = sourceIsB === (index == 1).B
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
      if (plan.stages.isEmpty) { state := drain } else { state := launch }
    }
  }

  private val stageDone = WireDefault(false.B)
  private val stages = plan.stages.map { entry =>
    val stage = Module(new ExecutionStage(model, entry, parallelism))
    stage.suggestName(s"stage_${entry.index}")
    val selected = stageIndex === entry.index.U
    val running = state === execute && selected
    stage.io.control.start := state === launch && selected
    stage.io.in.ready := source.ready && running
    stage.io.in.dataValid := source.dataValid && running
    for (lane <- 0 until parallelism) { stage.io.in.data(lane) := source.data(lane) }
    stage.io.out.ready := destination.ready && running
    when(state === launch && selected) {
      when(sourceIsB) { lengthA := entry.output.elements.U }.otherwise { lengthB := entry.output.elements.U }
    }
    (stage, running)
  }
  if (stages.nonEmpty) {
    assert(PopCount(VecInit(stages.map { case (stage, _) => stage.io.control.busy })) <= 1.U,
      "Only one execution stage may be active")
    // One-hot selection avoids a priority mux chain through every generated stage.
    source.request := Mux1H(stages.map { case (stage, selected) => selected -> stage.io.in.request })
    source.address := Mux1H(stages.map { case (stage, selected) =>
      val address = Wire(chiselTypeOf(source.address))
      address := stage.io.in.address
      selected -> address
    })
    source.enable := Mux1H(stages.map { case (stage, selected) => selected -> stage.io.in.enable })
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
    assert(!readRequest.io.busy, "Cannot launch a stage with an outstanding tensor read")
    memoryA.io.clear := sourceIsB
    memoryB.io.clear := !sourceIsB
    state := execute
  }
  when(state === execute && stageDone) {
    assert(destination.fire && destination.bits.last, "Stage completion must commit the final destination beat")
    assert(!readRequest.io.busy && !source.request, "Cannot switch tensor ownership before reads complete")
    sourceIsB := !sourceIsB
    if (plan.stages.nonEmpty) {
      when(stageIndex === (plan.stages.size - 1).U) { state := drain }.otherwise {
        stageIndex := stageIndex + 1.U
        state := launch
      }
    }
  }

  private val reader = withReset(reset.asBool || (state =/= drain)) {
    Module(new TensorReader(plan.output.elements, parallelism, plan.output.bitWidth))
  }
  reader.io.in.ready := source.ready && state === drain
  reader.io.in.dataValid := source.dataValid && state === drain
  for (lane <- 0 until parallelism) { reader.io.in.data(lane) := source.data(lane) }
  reader.io.out.ready := io.out.ready && state === drain
  io.out.valid := reader.io.out.valid && state === drain
  io.out.bits := reader.io.out.bits
  when(state === drain) {
    source.request := reader.io.in.request
    source.address := reader.io.in.address
    source.enable := reader.io.in.enable
  }
  private val finished = io.out.fire && io.out.bits.last
  when(finished) {
    assert(!readRequest.io.busy && !source.request, "Cannot clear tensor memories before reads complete")
    memoryA.io.clear := true.B
    memoryB.io.clear := true.B
    lengthA := plan.input.elements.U
    lengthB := plan.capacity.U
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
