package generator

import chisel3._
import chisel3.util._
import interfaces._
import control._
import config.NumericalPrecision
import model.QuantizedModel
import config.Profiling

/** Compile-time boundary: retained cycle-exact P=1 scheduler or shared banked scalar lanes. */
class ModelExecutor(model: QuantizedModel, parallelism: Int,
                    precision: NumericalPrecision = NumericalPrecision.fromSystemProperties,
                    chainOperators: Boolean = SchedulingPlan.chainingEnabled,
                    eliminateViews: Boolean = SchedulingPlan.viewsEnabled) extends Module {
  require(parallelism > 0 && isPow2(parallelism), "Execution parallelism must be a positive power of two")
  val plan = SchedulingPlan.build(model, chainOperators, eliminateViews)
  val io = IO(new ModelSchedulerIO(parallelism, plan.input.bitWidth, plan.output.bitWidth, plan.stages.size))
  if (parallelism == 1) {
    println(s"Memory pipelining=${config.MemoryPipelining.enabled}: depth=0; scalar MemoryHandler retains existing registered RAM boundary")
    val load :: launch :: execute :: launchDrain :: drain :: Nil = Enum(5)
    val state = RegInit(load)
    val stageIndex = RegInit(0.U(math.max(1, log2Ceil(plan.stages.size max 1)).W))
    val needsSkip = plan.stages.exists(_.readSkip)
    val handler = Module(new MemoryHandler(plan.capacity, plan.storageWidth, plan.input.elements,
      if (needsSkip) Some(plan.capacity) else None, activationDepths = Some(plan.activationDepths)))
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
    handler.io.saveToSkip := false.B
    handler.io.skipOnly := false.B
    handler.io.readSkip := false.B
    handler.io.skipReadAddress.valid := false.B
    handler.io.skipReadAddress.bits := 0.U

    /** The source layout is fixed by the preceding planned stage.  Give each
      * shared-window row its physical channel stride at elaboration time, rather
      * than selecting it in the per-read address cone.
      */
    def windowReadStride(stage: StagePlan, window: Window): Int =
      stage.inputStorage.channelStride(stage.head.input.shape).getOrElse(window.height * window.width)

    val windows = plan.stages.flatMap(_.accessPattern match {
      case p: Window => Some(p)
      case _ => None
    })
    val sharedWindow = if (windows.nonEmpty) {
      val limits = WindowLimits(windows)
      val controller = Module(new WindowControl(limits, plan.capacity, plan.storageWidth))
      controller.suggestName("sharedWindow")
      val rows = VecInit(plan.stages.map { entry =>
        val row = Wire(new WindowConfig(limits))
        entry.accessPattern match {
          case p: Window => WindowConfig.assign(row, p, windowReadStride(entry, p))
          case _ => WindowConfig.assign(row, windows.head)
        }
        row
      })
      val isConv = VecInit(plan.stages.map(_.accessPattern.isInstanceOf[Window].B))
      controller.io.config := rows(stageIndex)
      controller.io.traversal.start := state === launch && isConv(stageIndex)
      controller.io.traversal.advance := false.B
      controller.io.output.advance := false.B
      Some(controller)
    } else None

    val stages = plan.stages.map { entry =>
      val stage = Module(new StageScheduler(model, entry, 1, precision))
      stage.suggestName(s"stage_${entry.index}")
      val selected = stageIndex === entry.index.U
      val running = state === execute && selected
      val starting = state === launch && selected
      stage.io.control.start := starting
      stage.io.in.valid := handler.io.read.out.valid && running
      stage.io.in.bits := handler.io.read.out.bits
      stage.skipData.foreach(_ := handler.io.skipData)
      stage.io.out.ready := handler.io.write.stream.ready && running
      val tap = Wire(new TraversalRequest(1, plan.capacity, plan.storageWidth))
      tap := 0.U.asTypeOf(tap)
      entry.accessPattern match {
        case p: Window =>
          val controller = sharedWindow.get
          tap := controller.io.traversal.request
          when(running) {
            controller.io.traversal.advance := handler.io.read.advance
            controller.io.output.advance := handler.io.write.stream.fire
            handler.io.write.address := controller.io.output.address
            when(stage.io.out.valid) {
              assert(controller.io.output.valid && stage.io.out.bits.last === controller.io.output.last,
                "Convolution output position mismatch")
            }
          }
          when(starting) {
            handler.io.writeConfig.addressed := true.B
          }
        case p: PoolWindow =>
          val controller = Module(new PoolControl(p, plan.capacity, plan.storageWidth,
            entry.inputStorage.channelStride(p.shape)))
          controller.io.start := starting
          controller.io.advance := handler.io.read.advance && running
          tap := controller.io.request
        case p: Sequential =>
          val controller = Module(new SequentialTraversal(p, 1, plan.capacity, plan.storageWidth,
            staticLayout = entry.inputStorage))
          controller.io.start := starting
          controller.io.advance := handler.io.read.advance && running
          tap := controller.io.request
      }
      when(starting) {
        handler.io.writeConfig.length := entry.output.elements.U
        handler.io.saveToSkip := entry.saveToSkip.B
        handler.io.skipOnly := entry.skipOnly.B
        handler.io.readSkip := entry.readSkip.B
      }
      if (entry.readSkip) {
        val skipTraversal = Module(new SequentialTraversal(Sequential(entry.head.input.shape), 1,
          plan.capacity, plan.storageWidth, staticLayout = entry.skipStorage.get))
        skipTraversal.io.start := starting
        skipTraversal.io.advance := handler.io.read.advance && running
        when(running) {
          handler.io.skipReadAddress.valid := true.B
          handler.io.skipReadAddress.bits := skipTraversal.io.request.address(0)
          assert(skipTraversal.io.request.last === tap.last, "Add operands must advance together")
        }
      }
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
        "Only one memory-to-memory stage may be active")
    }
    val outputController = Module(new SequentialTraversal(Sequential(plan.output.shape),
      1, plan.capacity, plan.storageWidth,
      staticLayout = plan.outputStorage))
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
    io.status.inferenceStarted := io.in.fire && io.in.bits.last
    io.status.inferenceCompleted := (if (plan.stages.isEmpty) io.status.inferenceStarted else
      state === execute && handler.io.write.completed && stageIndex === (plan.stages.size - 1).U)
    io.status.stage := stageIndex
    io.status.sourceIsB := handler.io.status.sourceIsB
    io.status.stageStarted := state === launch
    io.status.stageFinished := state === execute && handler.io.write.completed
    Profiling {
      StageMeasurements.report(io.status, 1, Seq(stages.map(_.io.in.fire).foldLeft(false.B)(_ || _)),
        Seq(stages.map(_.io.out.fire).foldLeft(false.B)(_ || _)), 0.U, false.B, false.B, false.B)
    }
    StreamChecks.assertStable(io.out)
  } else {
    val banked = Module(new BankedModelExecutor(model, parallelism, precision, chainOperators, eliminateViews))
    io.in <> banked.io.in
    io.out <> banked.io.out
    io.status := banked.io.status
  }
}
