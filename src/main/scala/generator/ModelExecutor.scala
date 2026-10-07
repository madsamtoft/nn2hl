package generator

import chisel3._
import chisel3.util._
import interfaces._
import memory.TensorMemory
import control.{Sequential, Window, WindowLimits, WindowConfig, WindowControl}
import model.QuantizedModel
import config.Verification

/** Sequential stage scheduler sharing exactly two banked activation tensor memories. */
class ModelExecutor(model: QuantizedModel, parallelism: Int) extends Module {
  require(parallelism == 1, "Sequential execution supports one value per cycle")
  val plan: ExecutionPlan = ExecutionPlan.build(model)
  val io = IO(new ModelExecutionIO(parallelism, plan.input.bitWidth, plan.output.bitWidth, plan.stages.size))
  private val load :: launch :: execute :: launchDrain :: drain :: Nil = Enum(5)
  private val state = RegInit(load)
  private val stageIndex = RegInit(0.U(math.max(1, log2Ceil(plan.stages.size max 1)).W))
  private val sourceIsB = RegInit(false.B)
  private val countWidth = math.max(1, log2Ceil(plan.capacity + 1))
  private val lengthA = if (Verification.enabled) Some(RegInit(plan.input.elements.U(countWidth.W))) else None
  private val lengthB = if (Verification.enabled) Some(RegInit(plan.capacity.U(countWidth.W))) else None

  val memoryA = Module(new TensorMemory(plan.capacity, parallelism, plan.storageWidth, true))
  val memoryB = Module(new TensorMemory(plan.capacity, parallelism, plan.storageWidth, true))
  private val spaced = Seq.fill(2)(RegInit(false.B))
  private val planeElements = Seq.fill(2)(RegInit(1.U(countWidth.W)))
  private val planeStride = Seq.fill(2)(RegInit(1.U(countWidth.W)))
  private val writeAddress = WireDefault(0.U(math.max(1, log2Ceil(plan.capacity)).W))
  for ((memory, i) <- Seq(memoryA, memoryB).zipWithIndex) {
    memory.io.writeLayout.get.enabled := spaced(i)
    memory.io.writeLayout.get.address := writeAddress
  }
  memoryA.io.length.foreach(_ := lengthA.get)
  memoryB.io.length.foreach(_ := lengthB.get)
  private val memorySource = Wire(new TensorReadPort(parallelism, plan.capacity, plan.storageWidth))
  // Ownership stays fixed until the operation's final write commits.
  private val readIsB = sourceIsB
  private val destination = Wire(new TensorStreamPort(parallelism, plan.storageWidth))
  memorySource.ready := Mux(readIsB, memoryB.io.read.ready, memoryA.io.read.ready)
  memorySource.data := Mux(readIsB, memoryB.io.read.data, memoryA.io.read.data)
  memorySource.dataValid := Mux(readIsB, memoryB.io.read.dataValid, memoryA.io.read.dataValid)
  memorySource.request := false.B
  memorySource.address := 0.U.asTypeOf(memorySource.address)
  memorySource.enable := 0.U.asTypeOf(memorySource.enable)
  memorySource.release := false.B
  destination.valid := false.B
  destination.bits := 0.U.asTypeOf(destination.bits)
  destination.ready := Mux(readIsB, memoryA.io.write.ready, memoryB.io.write.ready)

  for ((memory, index) <- Seq(memoryA, memoryB).zipWithIndex) {
    val selected = readIsB === (index == 1).B
    memory.io.clear := false.B
    memory.io.read.request := memorySource.request && selected
    // Layout belongs to the controller connections; RAM sees physical addresses.
    val plane = Mux(spaced(index), planeElements(index), 1.U)
    memory.io.read.address(0) := Mux(spaced(index),
      (memorySource.address(0) / plane) * planeStride(index) +
        memorySource.address(0) % plane,
      memorySource.address(0))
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

  // Model document -> configuration table -> one physical convolution controller.
  // The active row is latched into the controller on each convolution launch.
  private val windows = plan.stages.flatMap(stage => stage.accessPattern match {
    case window: Window => Some(window)
    case _ => None
  })
  private val sharedWindow = if (windows.nonEmpty) {
    require(parallelism == 1, "Convolution uses one shared scalar window controller")
    val limits = WindowLimits(windows)
    val controller = Module(new WindowControl(limits, plan.capacity))
    controller.suggestName("sharedWindow")
    val configurations = VecInit(plan.stages.map { entry =>
      val row = Wire(new WindowConfig(limits))
      val window = entry.accessPattern match {
        case p: Window => p
        case _ => windows.head // Unused row for a non-convolution operation.
      }
      WindowConfig.assign(row, window)
      row
    })
    val isConvolution = VecInit(plan.stages.map(_.accessPattern.isInstanceOf[Window].B))
    controller.io.config := configurations(stageIndex)
    controller.io.start := state === launch && isConvolution(stageIndex)
    controller.io.advance := false.B
    controller.io.outputAdvance := false.B
    Some(controller)
  } else None

  private val stageDone = WireDefault(false.B)
  private val stages = plan.stages.map { entry =>
    val stage = Module(new ExecutionStage(model, entry, parallelism, plan.capacity, plan.storageWidth))
    stage.suggestName(s"stage_${entry.index}")
    val selected = stageIndex === entry.index.U
    val running = state === execute && selected
    stage.io.control.start := state === launch && selected
    stage.io.window.foreach { window =>
      val controller = sharedWindow.get
      window.address := controller.io.address
      window.valid := controller.io.valid && running
      window.padding := controller.io.padding
      window.first := controller.io.first
      window.endGroup := controller.io.endGroup
      window.last := controller.io.last
      when(running) {
        controller.io.advance := window.advance
        controller.io.outputAdvance := stage.io.out.fire
        writeAddress := controller.io.outputAddress
        when(stage.io.out.valid) {
          assert(controller.io.outputValid, "Result without an active output address")
          assert(stage.io.out.bits.last === controller.io.outputLast, "Output count mismatch")
        }
      }
    }
    stage.io.memory.ready := memorySource.ready && running
    stage.io.memory.data := memorySource.data
    stage.io.memory.dataValid := memorySource.dataValid && running
    when(running) {
      memorySource.request := stage.io.memory.request
      memorySource.address := stage.io.memory.address
      memorySource.enable := stage.io.memory.enable
    }
    stage.io.out.ready := destination.ready && running
    when(state === launch && selected) {
      val w = entry.accessPattern match { case p: Window => Some(p) case _ => None }
      for (i <- 0 until 2) {
        when(sourceIsB === (i == 0).B) {
          spaced(i) := w.isDefined.B
          planeElements(i) := w.map(p => p.outputHeight * p.outputWidth).getOrElse(1).U
          planeStride(i) := w.map(p => math.max(p.height * p.width, p.outputHeight * p.outputWidth)).getOrElse(1).U
        }
      }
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
    assert(Mux(sourceIsB, memoryB.io.full, memoryA.io.full),
      "The entire input tensor must be stored before starting an operation")
    memoryA.io.clear := sourceIsB
    memoryB.io.clear := !sourceIsB
    state := execute
  }
  when(state === execute && stageDone) {
    assert(destination.fire && destination.bits.last, "Stage completion must commit the final destination beat")
    sourceIsB := !sourceIsB
    if (plan.stages.nonEmpty) {
      when(stageIndex === (plan.stages.size - 1).U) { state := launchDrain }.otherwise {
        stageIndex := stageIndex + 1.U
        state := launch
      }
    }
  }

  when(state === launchDrain) {
    state := drain
  }
  private val drainMemory = Wire(new TensorReadPort(parallelism, plan.capacity, plan.storageWidth))
  private val (drainOutput, _) = MemoryConnections.read(Sequential(plan.output.shape),
    state === launchDrain, drainMemory, parallelism, plan.capacity, plan.storageWidth)
  drainMemory.ready := memorySource.ready && state === drain
  drainMemory.data := memorySource.data
  drainMemory.dataValid := memorySource.dataValid && state === drain
  when(state === drain) {
    memorySource.request := drainMemory.request
    memorySource.address := drainMemory.address
    memorySource.enable := drainMemory.enable
  }
  io.out.valid := drainOutput.valid && state === drain
  io.out.bits.data := drainOutput.bits.data
  io.out.bits.laneValid := drainOutput.bits.laneValid
  io.out.bits.last := drainOutput.bits.last
  drainOutput.ready := io.out.ready && state === drain
  private val finished = io.out.fire && io.out.bits.last
  when(finished) {
    memoryA.io.clear := true.B
    memoryB.io.clear := true.B
    lengthA.foreach(_ := plan.input.elements.U)
    lengthB.foreach(_ := plan.capacity.U)
    spaced.foreach(_ := false.B)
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
