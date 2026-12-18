package generator

import chisel3._
import chisel3.util._
import config.{NumericalPrecision, Profiling}
import control._
import interfaces._
import memory._
import model.{QuantizedModel, ConvNode, LinearNode}
import operators.common.MAC
import config.HardwareConfig._

class ParallelSchedulerMetrics(capacity: Int, parallelism: Int) extends Bundle {
  val enqueued = UInt(math.max(1, log2Ceil(capacity + 1)).W)
  val committed = UInt(math.max(1, log2Ceil(capacity + 1)).W)
  val physicalReads = UInt(log2Ceil(parallelism + 1).W)
  val physicalWrites = UInt(log2Ceil(parallelism + 1).W)
  val readConflict = Bool()
  val readStall = Bool()
  val writeStall = Bool()
  val laneInput = Vec(parallelism, Bool())
  val laneOutput = Vec(parallelism, Bool())
  val laneBusy = Vec(parallelism, Bool())
  val drained = Bool()
  val parameters = new ConvParameterTraffic(parallelism)
  val logicalReads = UInt(log2Ceil(parallelism + 1).W)
  val padding = UInt(log2Ceil(parallelism + 1).W)
  val activationWait = UInt(log2Ceil(parallelism + 1).W)
  val resultWait = UInt(log2Ceil(parallelism + 1).W)
}

/** Banked scheduler for P>1. Unsupported heads retain one scalar chain, sharing
  * the activation fabric; no secondary activation tensors or parameter copies.
  */
class BankedModelExecutor(model: QuantizedModel, parallelism: Int,
                          precision: NumericalPrecision, chainOperators: Boolean = SchedulingPlan.chainingEnabled,
                          eliminateViews: Boolean = SchedulingPlan.viewsEnabled,
                          dualPortActivation: Boolean = config.HardwareConfig.dualPortEnabled,
                          pipelining: Boolean = config.MemoryPipelining.enabled) extends Module {
  require(parallelism > 0 && isPow2(parallelism))
  val plan = SchedulingPlan.build(model, chainOperators, eliminateViews)
  val needsSkip = plan.skipCapacity.isDefined
  val stageControlPlan = config.MemoryPipelining.stageControlPlan(pipelining,
    plan.stages.map(BankedStageScheduler.lanes(_, parallelism)))
  val architecturalPlan = config.MemoryPipelining.architecturalPlan(pipelining, parallelism,
    plan.stages.map(BankedStageScheduler.lanes(_, parallelism)))
  val io = IO(new ModelSchedulerIO(parallelism, plan.input.bitWidth, plan.output.bitWidth, plan.stages.size))
  val metrics = if (Profiling.enabled) Some(IO(Output(new ParallelSchedulerMetrics(plan.capacity, parallelism)))) else None
  val configureLoad :: load :: waitLoad :: launch :: execute :: launchDrain :: drain :: restart :: Nil = Enum(8)
  val state = RegInit(configureLoad)
  val stageIndex = RegInit(0.U(math.max(1, log2Ceil(plan.stages.size max 1)).W))
  // Four reserved transactions cover the physical read/assembly pipeline while
  // keeping the oldest-first arbitration bounded independently of lane count.
  val fabric = Module(new BankedActivationMemory(plan.capacity, parallelism, plan.storageWidth,
    queueDepth = 4, dualPortActivation = dualPortActivation, pipelining = pipelining,
    activationDepths = Some(plan.activationDepths)))
  val skip = plan.skipCapacity.map { depth =>
    Module(new BankedActivationMemory(plan.capacity, parallelism, plan.storageWidth,
      queueDepth = 4, dualPortActivation = dualPortActivation, pipelining = pipelining,
      singleBuffer = true, singleBufferDepth = Some(depth)))
  }
  val writeDelivery = if (architecturalPlan.fabricWriteDepth > 0)
    Some(Module(new StageWriteDelivery(plan.capacity, parallelism, plan.storageWidth, architecturalPlan.write.radix))) else None
  skip.foreach { memory =>
    memory.io.restart := state === restart
    memory.io.configure.valid := false.B
    memory.io.configure.bits.load := true.B
    memory.io.configure.bits.length := 1.U
    memory.io.read.valid := false.B
    memory.io.read.bits := 0.U.asTypeOf(memory.io.read.bits)
    memory.io.response.ready := false.B
    memory.io.write.valid := false.B
    memory.io.write.bits := 0.U.asTypeOf(memory.io.write.bits)
  }
  fabric.io.restart := state === restart
  fabric.io.configure.valid := state === configureLoad
  fabric.io.configure.bits.load := state === configureLoad
  fabric.io.configure.bits.length := plan.input.elements.U
  fabric.io.read.valid := false.B
  fabric.io.read.bits := 0.U.asTypeOf(fabric.io.read.bits)
  fabric.io.response.ready := false.B
  fabric.io.write.valid := false.B
  fabric.io.write.bits := 0.U.asTypeOf(fabric.io.write.bits)
  val loadPosition = RegInit(0.U(math.max(1, log2Ceil(plan.capacity + 1)).W))
  io.in.ready := state === load && writeDelivery.map(_.io.in.ready).getOrElse(fabric.io.write.ready)
  if (writeDelivery.isEmpty) {
    when(state === load) {
      fabric.io.write.valid := io.in.valid
      fabric.io.write.bits.last := io.in.bits.last
      for (l <- 0 until parallelism) {
        fabric.io.write.bits.address(l) := loadPosition + l.U
        fabric.io.write.bits.data(l) := io.in.bits.data(l)
        fabric.io.write.bits.enable(l) := io.in.bits.laneValid(l)
      }
    }
  }
  when(io.in.fire) {
    for (l <- 0 until parallelism) {
      assert(io.in.bits.laneValid(l) === (loadPosition +& l.U < plan.input.elements.U), "Model input must have a packed prefix mask")
    }
    loadPosition := loadPosition + PopCount(io.in.bits.laneValid)
    when(io.in.bits.last) { state := waitLoad }
  }
  when(state === configureLoad && fabric.io.configure.fire) { state := load; loadPosition := 0.U }
  when(state === waitLoad && fabric.io.completed) {
    state := (if (plan.stages.isEmpty) launchDrain else launch)
  }
  val selectedDrained = WireDefault(false.B)
  val launchAccepted = WireDefault(false.B)
  val stageFinished = WireDefault(false.B)
  // Completion pulses can differ: each destination must physically commit.
  val primaryComplete = if (needsSkip) Some(RegInit(false.B)) else None
  val skipComplete = if (needsSkip) Some(RegInit(false.B)) else None
  primaryComplete.foreach { done =>
    when(fabric.io.completed) { done := true.B }
    when(state === launch) { done := false.B }
  }
  skipComplete.foreach { done =>
    when(skip.get.io.completed) { done := true.B }
    when(state === launch) { done := false.B }
  }
  metrics.foreach { m =>
    m.enqueued := fabric.io.enqueued; m.committed := fabric.io.committed
    m.physicalReads := fabric.traffic.get.reads
    m.physicalWrites := fabric.traffic.get.writes
    m.readConflict := fabric.io.read.fire && (for (l <- 0 until parallelism; k <- 0 until l) yield {
      fabric.io.read.bits.enable(l) && fabric.io.read.bits.enable(k) &&
        fabric.banking.bank(fabric.io.read.bits.address(l)) === fabric.banking.bank(fabric.io.read.bits.address(k)) &&
        fabric.io.read.bits.address(l) =/= fabric.io.read.bits.address(k) &&
        (if (dualPortActivation) (l / fabric.bankCount == k / fabric.bankCount).B else true.B)
    }).foldLeft(false.B)(_ || _)
    m.readStall := fabric.io.read.stalled; m.writeStall := fabric.io.write.stalled
    m.laneInput := VecInit(Seq.fill(parallelism)(false.B))
    m.laneOutput := VecInit(Seq.fill(parallelism)(false.B))
    m.laneBusy := VecInit(Seq.fill(parallelism)(false.B))
    m.drained := selectedDrained
    m.parameters := 0.U.asTypeOf(m.parameters)
    m.logicalReads := Mux(fabric.io.read.fire, PopCount(fabric.io.read.bits.enable), 0.U)
    m.padding := Mux(fabric.io.read.fire, PopCount(fabric.io.read.bits.laneValid) - PopCount(fabric.io.read.bits.enable), 0.U)
    m.activationWait := 0.U; m.resultWait := 0.U
  }
  val writeSources = scala.collection.mutable.ArrayBuffer.empty[(Bool, StageWritePacket)]
  writeDelivery.foreach { delivery =>
    // Loading shares the same ingress cut, so no global load/execute payload
    // selection remains between the retained token and fabric write capture.
    val input = Wire(new StageWritePacket(plan.capacity, parallelism, plan.storageWidth))
    input.primary := true.B
    input.skip := false.B
    input.write.last := io.in.bits.last
    for (l <- 0 until parallelism) {
      input.write.address(l) := loadPosition + l.U
      input.write.data(l) := io.in.bits.data(l)
      input.write.enable(l) := io.in.bits.laneValid(l)
    }
    writeSources += ((state === load && io.in.valid, input))
    delivery.io.primary.ready := fabric.io.write.ready
    delivery.io.skip.ready := skip.map(_.io.write.ready).getOrElse(false.B)
    fabric.io.write.valid := delivery.io.primary.valid
    fabric.io.write.bits := delivery.io.primary.bits
    skip.foreach { memory =>
      memory.io.write.valid := delivery.io.skip.valid
      memory.io.write.bits := delivery.io.skip.bits
    }
  }
  val macStages = plan.stages.filter(e => e.head.node.isInstanceOf[ConvNode] || e.head.node.isInstanceOf[LinearNode])
  val sharedMacs = if (macStages.nonEmpty) Seq.fill(parallelism)(Module(new MAC(activationBitWidth, accumulatorBitWidth))) else Seq.empty
  val macRequests = scala.collection.mutable.ArrayBuffer.empty[(StagePlan, Vec[SharedMacPort])]
  private val requantGroups = RequantizeSharing.groups(plan.stages, parallelism)
  private val sitesByStage = requantGroups.flatten.groupBy(_.stage)
  // Split a large stage decode into shared upper branches and local
  // one-hot leaves. State, index and accepted launch travel together.
  private val stageTree = stageControlPlan.groups
  private val stageRoots = stageTree.levels.dropRight(1).foldLeft(
    Seq((stageIndex, state === launch, state === execute, launchAccepted))) { (parents, count) =>
    Seq.tabulate(count) { i =>
      val (index, launchPhase, executePhase, accepted) = parents(i / stageTree.radix)
      def copy(flag: Bool): Bool = PipelineNetwork.preserve(RegNext(flag, false.B))
      (PipelineNetwork.preserve(RegNext(index)), copy(launchPhase), copy(executePhase), copy(accepted))
    }
  }
  val stages = plan.stages.map { entry =>
    val selected = stageIndex === entry.index.U
    val (index, launching, executing, accepted) = stageRoots(if (stageTree.active) entry.index / stageTree.radix else 0)
    val local = index === entry.index.U
    def control(value: Bool, name: String): Bool =
      if (stageTree.active) RegNext(value, false.B).suggestName(s"${name}_${entry.index}") else value
    val active = control(local && (launching || executing), "stageActive")
    val running = control(local && executing, "stageRunning")
    val n = BankedStageScheduler.lanes(entry, parallelism)
    Profiling {
      println(s"Stage ${entry.index} ${entry.head.node.name}: requested P=$parallelism, scalar instances=$n" +
        (if (!BankedStageScheduler.parallel(entry)) s" (scalar fallback: ${entry.head.node.nodeType})" else ""))
    }
    val stage = withReset(reset.asBool || !active) {
      Module(new BankedStageScheduler(model, entry, parallelism, plan.capacity, plan.storageWidth, precision,
        readReservations = fabric.slots, pipelining = pipelining,
        sharedMac = entry.head.node.isInstanceOf[ConvNode] || entry.head.node.isInstanceOf[LinearNode],
        requantSites = sitesByStage.getOrElse(entry.index, Seq.empty)))
    }
    stage.shared.foreach(ports => macRequests += ((entry, ports)))
    stage.suggestName(s"stage_${entry.index}")
    val destinationsReady = (if (entry.skipOnly) true.B else fabric.io.configure.ready) &&
      (if (entry.saveToSkip) skip.get.io.configure.ready else true.B)
    val starting = selected && state === launch && destinationsReady
    stage.io.start := control(if (stageTree.depth > 1) local && launching && accepted else starting, "stageStart")
    stage.io.read.ready := running && fabric.io.read.ready
    stage.io.response.valid := running && fabric.io.response.valid
    stage.io.response.bits := fabric.io.response.bits
    stage.io.write.ready := writeDelivery.map(_.io.in.ready).getOrElse(running && fabric.io.write.ready)
    writeDelivery.foreach { _ =>
      val packet = Wire(new StageWritePacket(plan.capacity, parallelism, plan.storageWidth))
      packet.write := stage.io.write.bits
      packet.primary := (!entry.skipOnly).B
      packet.skip := entry.saveToSkip.B
      writeSources += ((stage.io.write.valid, packet))
      // The producer owns complete packet validity and resets it while inactive.
      // Read acceptance is already fenced by running, and completion drains all
      // writes. Do not broadcast running into payload selection or capture CE.
      when(stage.io.write.valid) { assert(running, "Inactive stage offered a write packet") }
    }
    if (entry.readSkip) {
      stage.skipRead.get.ready := running && skip.get.io.read.ready
      stage.skipResponse.get.valid := running && skip.get.io.response.valid
      stage.skipResponse.get.bits := skip.get.io.response.bits
      when(running) {
        skip.get.io.read.valid := stage.skipRead.get.valid
        skip.get.io.read.bits := stage.skipRead.get.bits
        skip.get.io.response.ready := stage.skipResponse.get.ready
      }
    }
    if (stageControlPlan.registered) {
      when(stage.io.start) {
        assert(active && !running, "Registered stage start must precede transaction acceptance")
      }
      // The old stage may remain enabled through the distribution latency. Its physical
      // completion barrier must already have drained every request and write.
      when(running && !(selected && state === execute)) {
        assert(stage.io.drained && !stage.io.read.valid && !stage.io.write.valid,
          "Registered stage control outlived an undrained stage")
      }
    }
    when(selected && state === launch) {
      launchAccepted := destinationsReady
      fabric.io.configure.valid := (!entry.skipOnly).B && (if (entry.saveToSkip) skip.get.io.configure.ready else true.B)
      fabric.io.configure.bits.length := entry.output.elements.U
      if (entry.saveToSkip) {
        skip.get.io.configure.valid := (if (entry.skipOnly) true.B else fabric.io.configure.ready)
        skip.get.io.configure.bits.length := entry.output.elements.U
      }
    }
    when(running) {
      fabric.io.read.valid := stage.io.read.valid
      fabric.io.read.bits := stage.io.read.bits
      fabric.io.response.ready := stage.io.response.ready
      if (writeDelivery.isEmpty) {
        fabric.io.write.valid := stage.io.write.valid
        fabric.io.write.bits := stage.io.write.bits
      }
      selectedDrained := stage.io.drained && !writeDelivery.map(_.io.busy).getOrElse(false.B)
      stageFinished := (if (entry.skipOnly) true.B else fabric.io.completed)
      metrics.foreach { m =>
        m.laneInput := stage.io.laneInput; m.laneOutput := stage.io.laneOutput; m.laneBusy := stage.io.laneBusy
        m.parameters := stage.parameterTraffic.get
        m.activationWait := PopCount(stage.waitTraffic.get.activation)
        m.resultWait := PopCount(stage.waitTraffic.get.result)
      }
    }
    if (entry.saveToSkip) {
      if (entry.skipOnly) {
        if (writeDelivery.isEmpty) stage.io.write.ready := running && skip.get.io.write.ready
        when(running) {
          if (writeDelivery.isEmpty) {
            fabric.io.write.valid := false.B
            skip.get.io.write.valid := stage.io.write.valid
            skip.get.io.write.bits := stage.io.write.bits
          }
          stageFinished := skip.get.io.completed
        }
      } else if (writeDelivery.isEmpty) {
        // A mirrored packet remains owned by the stage until both destinations
        // accept. Independent backpressure cannot duplicate or retract a half.
        val primarySent = RegInit(false.B)
        val skipSent = RegInit(false.B)
        stage.io.write.ready := running && (primarySent || fabric.io.write.ready) &&
          (skipSent || skip.get.io.write.ready)
        when(running) {
          fabric.io.write.valid := stage.io.write.valid && !primarySent
          skip.get.io.write.valid := stage.io.write.valid && !skipSent
          skip.get.io.write.bits := stage.io.write.bits
          when(fabric.io.write.fire) { primarySent := true.B }
          when(skip.get.io.write.fire) { skipSent := true.B }
          when(stage.io.write.fire) { primarySent := false.B; skipSent := false.B }
          stageFinished := (primaryComplete.get || fabric.io.completed) && (skipComplete.get || skip.get.io.completed)
        }
        when(starting) { primarySent := false.B; skipSent := false.B }
      } else {
        when(running) {
          stageFinished := (primaryComplete.get || fabric.io.completed) && (skipComplete.get || skip.get.io.completed)
        }
      }
    }
    stage
  }
  writeDelivery.foreach { delivery =>
    // One-hot transaction qualification replaces the wide priority mux of
    // stageRunning-controlled payloads. The fabric sees only retained tokens.
    val valid = VecInit(writeSources.map(_._1).toSeq)
    delivery.io.in.valid := valid.asUInt.orR
    delivery.io.in.bits := Mux1H(writeSources.toSeq)
    assert(PopCount(valid) <= 1.U, "Multiple stages offered write packets")
    when(state === launch || state === launchDrain || state === drain || state === configureLoad || state === restart) {
      assert(!delivery.io.busy, "Stage transition before write delivery drained")
    }
  }
  when(state === launch && launchAccepted) { state := execute }
  when(state === execute && stageFinished) {
    assert(selectedDrained, "Physical stage completion before scalar lane drain")
    if (plan.stages.nonEmpty) {
      when(stageIndex === (plan.stages.size - 1).U) { state := launchDrain }
        .otherwise { stageIndex := stageIndex + 1.U; state := launch }
    }
  }

  // Final row-major gather; tags for mask/last are queued at accepted requests.
  val outputTraversal = Module(new SequentialTraversal(Sequential(plan.output.shape), parallelism,
    plan.capacity, plan.storageWidth, staticLayout = plan.outputStorage))
  val outputMetadata = withReset(reset.asBool || state === restart) {
    Module(new Queue(new TensorPacket(parallelism, 1), math.max(4, 2 * parallelism)))
  }
  val outputEnded = RegInit(false.B)
  outputTraversal.io.start := state === launchDrain
  outputTraversal.io.advance := state === drain && fabric.io.read.fire
  outputMetadata.io.enq.valid := state === drain && fabric.io.read.fire
  outputMetadata.io.enq.bits := 0.U.asTypeOf(outputMetadata.io.enq.bits)
  outputMetadata.io.enq.bits.laneValid := outputTraversal.io.request.laneValid
  outputMetadata.io.enq.bits.last := outputTraversal.io.request.last
  private val acceptingStage = state === launch && launchAccepted
  private val completingStage = state === execute && stageFinished
  private val requantPorts = stages.flatMap(_.requantPorts).toMap
  val sharedRequantizers = requantGroups.map { group =>
    RequantizeSharing.connect(group, requantPorts, precision.requantizeFractionalBits, stageIndex,
      acceptingStage, completingStage, pipelining)
  }

  // Decode once on accepted launch. Keep ownership through the final commit,
  // independent of the optional delayed start and the lanes' local resets.
  private val macGroupSize = if (architecturalPlan.controlGroupSize > 0) architecturalPlan.controlGroupSize else parallelism
  private val macOwners = macRequests.toVector.map { case (entry, ports) =>
    val owners = (0 until parallelism by macGroupSize).map { first =>
      val owner = RegInit(false.B).suggestName(s"macOwner_${entry.index}_$first")
      when(acceptingStage) { owner := stageIndex === entry.index.U }
      when(completingStage) { owner := false.B }
      if (macGroupSize < parallelism) LaneControlDistribution.preserve(owner)
      config.Verification {
        assert(owner === (state === execute && stageIndex === entry.index.U), "MAC owner lost stage alignment")
      }
      owner
    }
    owners -> ports
  }
  for ((mac, lane) <- sharedMacs.zipWithIndex) {
    val owners = macOwners.map { case (select, ports) => select(lane / macGroupSize) -> ports(lane) }
    mac.io.xInput := Mux1H(owners.map { case (select, port) => select -> port.x })
    mac.io.yInput := Mux1H(owners.map { case (select, port) => select -> port.y })
    mac.io.first := Mux1H(owners.map { case (select, port) => select -> port.first })
    mac.io.enable := owners.map { case (select, port) => select && port.enable }.reduce(_ || _)
    owners.foreach { case (_, port) => port.result := mac.io.result }
  }
  outputMetadata.io.deq.ready := io.out.fire
  when(state === launchDrain) { state := drain; outputEnded := false.B }
  when(state === drain) {
    fabric.io.read.valid := !outputEnded && outputMetadata.io.enq.ready
    fabric.io.read.bits.address := outputTraversal.io.request.address
    fabric.io.read.bits.enable := outputTraversal.io.request.enable
    fabric.io.read.bits.laneValid := outputTraversal.io.request.laneValid
    when(fabric.io.read.fire && outputTraversal.io.request.last) { outputEnded := true.B }
    fabric.io.response.ready := io.out.ready && outputMetadata.io.deq.valid
  }
  io.out.valid := state === drain && fabric.io.response.valid && outputMetadata.io.deq.valid
  for (l <- 0 until parallelism) io.out.bits.data(l) := fabric.io.response.bits.data(l)
  io.out.bits.laneValid := outputMetadata.io.deq.bits.laneValid
  io.out.bits.last := outputMetadata.io.deq.bits.last
  val finished = io.out.fire && io.out.bits.last
  when(finished) { state := restart; stageIndex := 0.U }
  when(state === restart) { state := configureLoad }
  io.status.busy := Mux(state === load, loadPosition =/= 0.U || io.in.valid,
    state =/= configureLoad || io.in.valid)
  io.status.done := RegNext(finished, false.B)
  io.status.inferenceStarted := state === waitLoad && fabric.io.completed
  io.status.inferenceCompleted := (if (plan.stages.isEmpty) io.status.inferenceStarted else
    state === execute && stageFinished && stageIndex === (plan.stages.size - 1).U)
  io.status.stage := stageIndex
  io.status.sourceIsB := fabric.io.sourceIsB
  io.status.stageStarted := state === launch && launchAccepted
  io.status.stageFinished := state === execute && stageFinished
  metrics.foreach { m => StageMeasurements.report(io.status, parallelism, m.laneInput.toSeq,
    m.laneOutput.toSeq, m.physicalReads, m.readStall, m.writeStall, m.readConflict) }
  metrics.foreach(m => StageMeasurements.parameters(io.status, parallelism, m.parameters))
  metrics.foreach(m => StageMeasurements.delivery(io.status, parallelism, m.logicalReads,
    m.padding, m.activationWait, m.resultWait))
  StreamChecks.assertStable(io.out)
}
