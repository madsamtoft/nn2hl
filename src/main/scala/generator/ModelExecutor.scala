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
  handler.io.load.active := state === load
  handler.io.load.stream.valid := io.in.valid
  handler.io.load.stream.bits.data(0) := io.in.bits.data(0)
  handler.io.load.stream.bits.laneValid := io.in.bits.laneValid
  handler.io.load.stream.bits.last := io.in.bits.last
  io.in.ready := handler.io.load.stream.ready
  handler.io.writeConfig.start := state === launch
  handler.io.read.start := state === launch || state === launchDrain
  handler.io.writeConfig.length := 1.U
  handler.io.writeConfig.addressed := false.B
  handler.io.write.address := 0.U
  handler.io.write.stream.valid := false.B
  handler.io.write.stream.bits := 0.U.asTypeOf(handler.io.write.stream.bits)
  handler.io.read.request := 0.U.asTypeOf(handler.io.read.request)
  handler.io.read.out.ready := false.B
  handler.io.resetTensor := false.B

  // Layout belongs to the stored tensors, independently of the active operator.
  private val layouts = Seq.fill(2)(RegInit(0.U.asTypeOf(new ReadLayout(plan.capacity))))
  private val inputLayout = Mux(handler.io.status.sourceIsB, layouts(1), layouts(0))
  private val outputLayout = Wire(new ReadLayout(plan.capacity))
  outputLayout.spaced := false.B
  outputLayout.channelElements := 1.U
  outputLayout.channelStride := 1.U
  for ((layout, index) <- layouts.zipWithIndex) {
    when(state === launch && handler.io.status.sourceIsB =/= (index == 1).B) { layout := outputLayout }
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

  /** The source layout is fixed by the preceding planned stage.  Give each
    * shared-window row its physical channel stride at elaboration time, rather
    * than selecting it in the per-read address cone.
    */
  private def windowReadStride(stage: Int, window: Window): Int = {
    if (stage == 0) window.height * window.width
    else plan.stages(stage - 1).accessPattern match {
      case previous: Window => math.max(previous.height * previous.width,
        previous.outputHeight * previous.outputWidth)
      case _ => window.height * window.width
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
      entry.accessPattern match {
        case p: Window => WindowConfig.assign(row, p, windowReadStride(entry.index, p))
        case _ => WindowConfig.assign(row, windows.head)
      }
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
    stage.io.in.valid := handler.io.read.out.valid && running
    stage.io.in.bits := handler.io.read.out.bits
    stage.io.out.ready := handler.io.write.stream.ready && running
    val tap = Wire(new TraversalRequest(1, plan.capacity, plan.storageWidth))
    tap := 0.U.asTypeOf(tap)
    entry.accessPattern match {
      case p: Window =>
        val controller = sharedWindow.get
        scalar(tap, controller.io.address, controller.io.valid, controller.io.padding,
          controller.io.first, controller.io.endGroup, controller.io.last, 0)
        when(running) {
          controller.io.advance := handler.io.read.advance
          controller.io.outputAdvance := handler.io.write.stream.fire
          handler.io.write.address := controller.io.outputAddress
          when(stage.io.out.valid) {
            assert(controller.io.outputValid && stage.io.out.bits.last === controller.io.outputLast,
              "Convolution output position mismatch")
          }
        }
        when(starting) {
          handler.io.writeConfig.addressed := true.B
          outputLayout.spaced := true.B
          outputLayout.channelElements := (p.outputHeight * p.outputWidth).U
          outputLayout.channelStride := math.max(p.height * p.width, p.outputHeight * p.outputWidth).U
        }
      case p: PoolWindow =>
        val controller = Module(new PoolControl(p, plan.capacity, physicalLayout = true))
        controller.io.inputLayout.get := inputLayout
        controller.io.start := starting
        controller.io.advance := handler.io.read.advance && running
        scalar(tap, controller.io.address, controller.io.valid, controller.io.padding,
          controller.io.first, controller.io.endGroup, controller.io.last,
          -(BigInt(1) << (p.bitWidth - 1)))
      case p: Sequential =>
        val controller = Module(new SequentialTraversal(p, 1, plan.capacity, plan.storageWidth,
          staticChannelStride = inputChannelStride(entry.index, p.shape)))
        controller.io.start := starting
        controller.io.advance := handler.io.read.advance && running
        tap := controller.io.request
    }
    when(starting) { handler.io.writeConfig.length := entry.output.elements.U }
    when(running) {
      handler.io.read.request := tap
      handler.io.read.out.ready := stage.io.in.ready
      handler.io.write.stream.valid := stage.io.out.valid
      handler.io.write.stream.bits.data(0) := stage.io.out.bits.data(0)
      handler.io.write.stream.bits.laneValid := stage.io.out.bits.laneValid
      handler.io.write.stream.bits.last := stage.io.out.bits.last
      assert(stage.io.control.done === handler.io.write.completed, "Completion must commit the final memory write")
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
  outputController.io.advance := handler.io.read.advance && state === drain
  when(state === drain) {
    handler.io.read.request := outputController.io.request
    handler.io.read.out.ready := io.out.ready
  }
  io.out.valid := handler.io.read.out.valid && state === drain
  io.out.bits.data(0) := handler.io.read.out.bits.data(0)
  io.out.bits.laneValid := handler.io.read.out.bits.laneValid
  io.out.bits.last := handler.io.read.out.bits.last
  val finished = io.out.fire && io.out.bits.last
  handler.io.resetTensor := finished
  when(io.in.fire && io.in.bits.last) {
    state := (if (plan.stages.isEmpty) launchDrain else launch)
  }
  when(state === launch) { state := execute }
  when(state === execute && handler.io.write.completed) {
    if (plan.stages.nonEmpty) {
      when(stageIndex === (plan.stages.size - 1).U) { state := launchDrain }
        .otherwise { stageIndex := stageIndex + 1.U; state := launch }
    }
  }
  when(state === launchDrain) { state := drain }
  when(finished) { stageIndex := 0.U; state := load }
  io.status.busy := state =/= load || handler.io.load.busy
  io.status.done := RegNext(finished, false.B)
  io.status.stage := stageIndex
  io.status.sourceIsB := handler.io.status.sourceIsB
  io.status.stageStarted := state === launch
  io.status.stageFinished := state === execute && handler.io.write.completed
  StreamChecks.assertStable(io.out)
}
