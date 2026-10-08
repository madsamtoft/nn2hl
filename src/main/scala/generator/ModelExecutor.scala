package generator

import chisel3._
import chisel3.util._
import interfaces._
import control._
import model.QuantizedModel
import config.Verification

/** Scheduler: one shared memory handler and one shared convolution controller. */
class ModelExecutor(model: QuantizedModel, parallelism: Int) extends Module {
  require(parallelism == 1, "Sequential execution supports one value per cycle")
  val plan = ExecutionPlan.build(model)
  val io = IO(new ModelExecutionIO(1, plan.input.bitWidth, plan.output.bitWidth, plan.stages.size))
  private val load :: launch :: execute :: launchDrain :: drain :: Nil = Enum(5)
  private val state = RegInit(load)
  private val stageIndex = RegInit(0.U(math.max(1, log2Ceil(plan.stages.size max 1)).W))
  val handler = Module(new MemoryHandler(plan.capacity, plan.storageWidth, plan.input.elements))
  handler.io.loading := state === load
  handler.io.load.valid := io.in.valid
  handler.io.load.bits.data(0) := io.in.bits.data(0)
  handler.io.load.bits.laneValid := io.in.bits.laneValid
  handler.io.load.bits.last := io.in.bits.last
  io.in.ready := handler.io.load.ready
  handler.io.startOperation := state === launch
  handler.io.startRead := state === launch || state === launchDrain
  handler.io.outputLength := 1.U
  handler.io.addressedOutput := false.B
  handler.io.writeAddress := 0.U
  handler.io.write.valid := false.B
  handler.io.write.bits := 0.U.asTypeOf(handler.io.write.bits)
  handler.io.descriptor := 0.U.asTypeOf(handler.io.descriptor)
  handler.io.read.ready := false.B
  handler.io.resetTensor := false.B

  // Layout belongs to the stored tensors, independently of the active operator.
  private val layouts = Seq.fill(2)(RegInit(0.U.asTypeOf(new ReadLayout(plan.capacity))))
  private val inputLayout = Mux(handler.io.sourceIsB, layouts(1), layouts(0))
  private val outputLayout = Wire(new ReadLayout(plan.capacity))
  outputLayout.spaced := false.B
  outputLayout.channelElements := 1.U
  outputLayout.channelStride := 1.U
  for ((layout, index) <- layouts.zipWithIndex) {
    when(state === launch && handler.io.sourceIsB =/= (index == 1).B) { layout := outputLayout }
    when(handler.io.resetTensor) { layout := 0.U.asTypeOf(layout) }
  }

  /** Convolution is the only stage that writes a physically spaced tensor.
    * The following stage's shape fixes the logical plane size, and the prior
    * stage fixes its physical stride.  Keep that information in the execution
    * plan instead of selecting a generic runtime divider on every read.
    */
  private def inputChannelStride(stage: Int, shape: Seq[Int]): Option[Int] = {
    if (stage == 0) None
    else plan.stages(stage - 1).accessPattern match {
      case window: Window =>
        require(shape.length > 1 && shape.head == window.outChannels &&
          shape.tail.product == window.outputHeight * window.outputWidth,
          "Convolution output layout does not match the following stage input")
        Some(math.max(window.height * window.width, window.outputHeight * window.outputWidth))
      case _ => None
    }
  }

  val windows = plan.stages.flatMap(_.accessPattern match {
    case p: Window => Some(p)
    case _ => None
  })
  val sharedWindow = if (windows.nonEmpty) {
    val limits = WindowLimits(windows)
    val controller = Module(new WindowControl(limits, plan.capacity, physicalLayout = true))
    controller.suggestName("sharedWindow")
    val rows = VecInit(plan.stages.map { entry =>
      val row = Wire(new WindowConfig(limits))
      WindowConfig.assign(row, entry.accessPattern match { case p: Window => p; case _ => windows.head })
      row
    })
    val isConv = VecInit(plan.stages.map(_.accessPattern.isInstanceOf[Window].B))
    controller.io.config := rows(stageIndex)
    controller.io.inputLayout.get := inputLayout
    controller.io.start := state === launch && isConv(stageIndex)
    controller.io.advance := false.B
    controller.io.outputAdvance := false.B
    Some(controller)
  } else None

  def scalar(tap: TraversalRequest, address: UInt, valid: Bool, padding: Bool,
             first: Bool, endGroup: Bool, last: Bool, fill: BigInt): Unit = {
    tap.address(0) := address
    tap.enable(0) := valid && !padding
    tap.laneValid(0) := valid
    tap.first := first
    tap.endGroup := endGroup
    tap.last := last
    tap.paddingValue := fill.S(plan.storageWidth.W)
  }
  val stages = plan.stages.map { entry =>
    val stage = Module(new ExecutionStage(model, entry, 1))
    stage.suggestName(s"stage_${entry.index}")
    val selected = stageIndex === entry.index.U
    val running = state === execute && selected
    val starting = state === launch && selected
    stage.io.control.start := starting
    stage.io.in.valid := handler.io.read.valid && running
    stage.io.in.bits := handler.io.read.bits
    stage.io.out.ready := handler.io.write.ready && running
    val tap = Wire(new TraversalRequest(1, plan.capacity, plan.storageWidth))
    tap := 0.U.asTypeOf(tap)
    entry.accessPattern match {
      case p: Window =>
        val controller = sharedWindow.get
        scalar(tap, controller.io.address, controller.io.valid, controller.io.padding,
          controller.io.first, controller.io.endGroup, controller.io.last, 0)
        when(running) {
          controller.io.advance := handler.io.readAdvance
          controller.io.outputAdvance := handler.io.write.fire
          handler.io.writeAddress := controller.io.outputAddress
          when(stage.io.out.valid) {
            assert(controller.io.outputValid && stage.io.out.bits.last === controller.io.outputLast,
              "Convolution output position mismatch")
          }
        }
        when(starting) {
          handler.io.addressedOutput := true.B
          outputLayout.spaced := true.B
          outputLayout.channelElements := (p.outputHeight * p.outputWidth).U
          outputLayout.channelStride := math.max(p.height * p.width, p.outputHeight * p.outputWidth).U
        }
      case p: PoolWindow =>
        val controller = Module(new PoolControl(p, plan.capacity, physicalLayout = true))
        controller.io.inputLayout.get := inputLayout
        controller.io.start := starting
        controller.io.advance := handler.io.readAdvance && running
        scalar(tap, controller.io.address, controller.io.valid, controller.io.padding,
          controller.io.first, controller.io.endGroup, controller.io.last,
          -(BigInt(1) << (p.bitWidth - 1)))
      case p: Sequential =>
        val controller = Module(new SequentialTraversal(p, 1, plan.capacity, plan.storageWidth,
          staticChannelStride = inputChannelStride(entry.index, p.shape)))
        controller.io.start := starting
        controller.io.advance := handler.io.readAdvance && running
        tap := controller.io.request
    }
    when(starting) { handler.io.outputLength := entry.output.elements.U }
    when(running) {
      handler.io.descriptor := tap
      handler.io.read.ready := stage.io.in.ready
      handler.io.write.valid := stage.io.out.valid
      handler.io.write.bits.data(0) := stage.io.out.bits.data(0)
      handler.io.write.bits.laneValid := stage.io.out.bits.laneValid
      handler.io.write.bits.last := stage.io.out.bits.last
      assert(stage.io.control.done === handler.io.completed, "Completion must commit the final memory write")
    }
    stage
  }
  if (stages.nonEmpty) {
    assert(PopCount(VecInit(stages.map(_.io.control.busy))) <= 1.U,
      "Only one operation may be active")
  }
  val outputController = Module(new SequentialTraversal(Sequential(plan.output.shape),
    1, plan.capacity, plan.storageWidth,
    staticChannelStride = inputChannelStride(plan.stages.size, plan.output.shape)))
  outputController.io.start := state === launchDrain
  outputController.io.advance := handler.io.readAdvance && state === drain
  when(state === drain) {
    handler.io.descriptor := outputController.io.request
    handler.io.read.ready := io.out.ready
  }
  io.out.valid := handler.io.read.valid && state === drain
  io.out.bits.data(0) := handler.io.read.bits.data(0)
  io.out.bits.laneValid := handler.io.read.bits.laneValid
  io.out.bits.last := handler.io.read.bits.last
  val finished = io.out.fire && io.out.bits.last
  handler.io.resetTensor := finished
  when(io.in.fire && io.in.bits.last) {
    state := (if (plan.stages.isEmpty) launchDrain else launch)
  }
  when(state === launch) { state := execute }
  when(state === execute && handler.io.completed) {
    if (plan.stages.nonEmpty) {
      when(stageIndex === (plan.stages.size - 1).U) { state := launchDrain }
        .otherwise { stageIndex := stageIndex + 1.U; state := launch }
    }
  }
  when(state === launchDrain) { state := drain }
  when(finished) { stageIndex := 0.U; state := load }
  io.status.busy := state =/= load || handler.io.loadingBusy
  io.status.done := RegNext(finished, false.B)
  io.status.stage := stageIndex
  io.status.sourceIsB := handler.io.sourceIsB
  io.status.stageStarted := state === launch
  io.status.stageFinished := state === execute && handler.io.completed
  StreamChecks.assertStable(io.out)
}
