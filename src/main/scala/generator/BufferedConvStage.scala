package generator

import chisel3._
import chisel3.experimental.{ChiselAnnotation, annotate}
import chisel3.util._
import firrtl.AttributeAnnotation
import config.{NumericalPrecision, Profiling}
import config.HardwareConfig._
import control._
import interfaces._
import memory._
import model._

/** Output-channel groups share one buffered activation window. Each lane owns
  * complete reductions over its channel partition. The activation broadcast
  * and the parameter read ports track acceptance separately for each lane.
  */
class BufferedConvStage(model: QuantizedModel, plan: StagePlan, lanes: Int,
                        capacity: Int, width: Int, precision: NumericalPrecision,
                        pipelining: Boolean = config.MemoryPipelining.enabled, sharedMac: Boolean = false,
                        dualPort: Boolean = false) extends Module {
  require(lanes >= 2 && isPow2(lanes))
  private def bits(n: Int): Int = math.max(1, log2Ceil(n max 1))
  val p = plan.accessPattern.asInstanceOf[Window]
  val node = plan.head.node.asInstanceOf[ConvNode]
  val activeLaneIds = BankedStageScheduler.activeLaneIds(plan, lanes)
  private val plane = p.outputHeight * p.outputWidth
  private val groups = (p.outChannels + lanes - 1) / lanes
  val io = IO(new BankedStageSchedulerIO(lanes, capacity, width))
  val shared = if (sharedMac) Some(IO(Vec(lanes, new SharedMacPort))) else None
  shared.foreach { ports => for (l <- 0 until lanes if !activeLaneIds.contains(l)) {
    ports(l).x := 0.S; ports(l).y := 0.S; ports(l).enable := false.B; ports(l).first := false.B
  }}
  val waitTraffic = if (Profiling.enabled) Some(IO(Output(new LaneWaitTraffic(lanes)))) else None
  val parameterTraffic = if (Profiling.enabled) Some(IO(Output(new ConvParameterTraffic(lanes)))) else None
  val replayPlan = config.MemoryPipelining.replayPlan(pipelining, activeLaneIds.size, p.taps, plan.input.bitWidth)
  val windows = Module(new BufferedConvControl(p, lanes, capacity, width, plan.inputStorage, plan.input.bitWidth,
    pipelineSnapshot = replayPlan.registerSnapshot))
  windows.io.start := io.start
  io.read <> windows.io.read
  windows.io.response <> io.response
  // A shared elastic token separates snapshot selection from distributed lane
  // acceptance/parameter delivery. Snapshot ownership may advance only after
  // the whole operand and its identity have been captured here.
  val replay = if (replayPlan.registered) Some(Reg(new Bundle {
    val operand = chiselTypeOf(windows.io.operand)
    val tap = chiselTypeOf(windows.io.tap)
    val group = chiselTypeOf(windows.io.group)
    val position = chiselTypeOf(windows.io.position)
  })) else None
  replay.foreach { token =>
    // Keep the selected shared operand cut in fabric. Otherwise synthesis can
    // absorb it into every lane's DSP A1 register, leaving snapshot selection
    // and the distributed operand route in the same timing interval again.
    annotate(new ChiselAnnotation { override def toFirrtl: AttributeAnnotation =
      AttributeAnnotation(token.operand.toTarget, "dont_touch = \"yes\"") })
  }
  val replayValid = if (replayPlan.registered) Some(RegInit(false.B)) else None
  // A second retained token cuts lane-ready feedback into snapshot traversal.
  // The front register remains the shared physical cut before lane broadcast.
  val replayBack = replay.map(token => Reg(chiselTypeOf(token)))
  val replayBackValid = replayValid.map(_ => RegInit(false.B))
  val currentValid = replayValid.map(_ && !reset.asBool).getOrElse(windows.io.valid)
  val currentOperand = replay.map(_.operand).getOrElse(windows.io.operand)
  val currentTap = replay.map(_.tap).getOrElse(windows.io.tap)
  val currentGroup = replay.map(_.group).getOrElse(windows.io.group)
  val currentPosition = replay.map(_.position).getOrElse(windows.io.position)
  val accepted = RegInit(VecInit(activeLaneIds.map(_ => false.B)))
  val fires = WireDefault(VecInit(Seq.fill(lanes)(false.B)))
  val enabled = VecInit(activeLaneIds.map(l => currentGroup * lanes.U + l.U < p.outChannels.U))
  val allAccepted = if (replayPlan.registered)
    activeLaneIds.indices.map(i => !enabled(i) || accepted(i) || fires(activeLaneIds(i))).reduce(_ && _)
    else windows.io.advance
  if (replayPlan.registered) {
    val retire = currentValid && allAccepted
    windows.io.advance := !replayBackValid.get && !reset.asBool
    val capture = windows.io.valid && windows.io.advance
    when(retire) {
      replayValid.get := replayBackValid.get
      when(replayBackValid.get) { replay.get := replayBack.get }
      replayBackValid.get := false.B
    }
    when(capture) {
      when(!replayValid.get || (retire && !replayBackValid.get)) {
        replayValid.get := true.B
        replay.get.operand := windows.io.operand
        replay.get.tap := windows.io.tap
        replay.get.group := windows.io.group
        replay.get.position := windows.io.position
      }.otherwise {
        replayBackValid.get := true.B
        replayBack.get.operand := windows.io.operand
        replayBack.get.tap := windows.io.tap
        replayBack.get.group := windows.io.group
        replayBack.get.position := windows.io.position
      }
    }
    when(!reset.asBool) {
      assert(!replayBackValid.get || replayValid.get, "Back replay token requires front ownership")
    }
    val delivery = Wire(new StreamPort(chiselTypeOf(replay.get)))
    delivery.valid := currentValid
    delivery.bits := replay.get
    delivery.ready := allAccepted
    StreamChecks.assertStable(delivery)
  } else {
    windows.io.advance := activeLaneIds.indices.map(i => !enabled(i) || accepted(i) || fires(activeLaneIds(i))).reduce(_ && _)
  }
  for (i <- activeLaneIds.indices) {
    when(currentValid && allAccepted) { accepted(i) := false.B }
      .elsewhen(fires(activeLaneIds(i))) { accepted(i) := true.B }
  }
  io.laneInput := VecInit(Seq.fill(lanes)(false.B))
  io.laneOutput := VecInit(Seq.fill(lanes)(false.B))
  io.laneBusy := VecInit(Seq.fill(lanes)(false.B))
  waitTraffic.foreach(t => t := 0.U.asTypeOf(t))
  class Result extends Bundle {
    val address = UInt(bits(capacity).W)
    val data = SInt(width.W)
  }
  val laneControls = LaneControlDistribution(activeLaneIds, lanes, pipelining, io.start)
  val results = activeLaneIds.map(l => withReset(laneControls(l).reset) { Module(new Queue(new Result, 2)) })
  val resultByLane = activeLaneIds.zip(results).toMap
  val weights = ConvParameterBanks.partition(model.parameter(node.weight.name).values, p.outChannels, p.taps, lanes)
  val biases = ConvParameterBanks.partition(model.parameter(node.bias.name).values, p.outChannels, 1, lanes)
  private val pairedParameters = if (dualPort && activeLaneIds.size >= 2) {
    val weightAddress = currentGroup * p.taps.U + currentTap
    val first = currentTap === 0.U
    // Instantiate shared ROMs only for complete pairs of active lanes.
    activeLaneIds.grouped(2).take(activeLaneIds.size / 2).flatMap { pair =>
      def pairedRom(partitions: Vector[Vector[BigInt]], dataWidth: Int,
                    address: UInt, readEnabled: Bool): DualReadParameterMemory = {
        // Preserve each lane's local address order and concatenate without padding.
        val firstPartition = partitions(pair.head)
        val values = firstPartition ++ partitions(pair(1))
        val rom = Module(new DualReadParameterMemory(dataWidth, values.size,
          LinearParameterBanks.file(values, dataWidth, ConvParameterBanks.directory)))
        rom.io.clock := clock
        rom.io.address(0) := address
        rom.io.address(1) := address +& firstPartition.size.U
        for ((lane, port) <- pair.zipWithIndex) rom.io.enable(port) := fires(lane) && readEnabled
        rom
      }
      val weight = pairedRom(weights, weightBitWidth, weightAddress, true.B)
      val bias = pairedRom(biases, biasBitWidth, currentGroup, first)
      pair.zipWithIndex.map { case (lane, port) =>
        lane -> (weight.io.data(port).asSInt, bias.io.data(port).asSInt)
      }
    }.toMap
  } else Map.empty[Int, (SInt, SInt)]
  val cores = activeLaneIds.zipWithIndex.map { case (l, i) =>
    withReset(laneControls(l).reset) {
      val laneGroups = biases(l).size
      val core = Module(new StageScheduler(model, plan, 1, precision, externalConv = true,
        resultInstances = activeLaneIds.size, pipelining = pipelining, sharedMac = sharedMac))
      shared.foreach(_(l) <> core.shared.get)
      core.suggestName(s"lane_$l")
      core.io.control.start := laneControls(l).start && (laneGroups > 0).B
      core.io.in.valid := currentValid && enabled(i) && !accepted(i)
      core.io.in.bits.data(0) := currentOperand
      core.io.in.bits.laneValid(0) := true.B
      core.io.in.bits.first := currentTap === 0.U
      core.io.in.bits.endGroup := currentTap === (p.taps - 1).U
      core.io.in.bits.last := currentPosition === (plane - 1).U &&
        currentGroup === (laneGroups - 1 max 0).U && core.io.in.bits.endGroup
      fires(l) := core.io.in.fire
      core.convParameters.get := 0.U.asTypeOf(core.convParameters.get)
      if (laneGroups > 0) {
        pairedParameters.get(l) match {
          case Some((weight, bias)) =>
            core.convParameters.get.weight := weight
            core.convParameters.get.bias := bias
          case None =>
            val weight = Module(new ParameterMemory(weightBitWidth, weights(l).size,
              LinearParameterBanks.file(weights(l), weightBitWidth, ConvParameterBanks.directory)))
            val bias = Module(new ParameterMemory(biasBitWidth, biases(l).size,
              LinearParameterBanks.file(biases(l), biasBitWidth, ConvParameterBanks.directory)))
            weight.io.clock := clock
            bias.io.clock := clock
            weight.io.enable := fires(l)
            weight.io.address := currentGroup * p.taps.U + currentTap
            bias.io.enable := fires(l) && core.io.in.bits.first
            bias.io.address := currentGroup
            core.convParameters.get.weight := weight.io.data.asSInt
            core.convParameters.get.bias := bias.io.data.asSInt
        }
        if (replayPlan.registered) {
          when(fires(l)) { assert(currentGroup < laneGroups.U) }
        } else {
          when(fires(l)) { assert(windows.io.group < laneGroups.U) }
        }
      }
      val spatial = RegInit(0.U(bits(plane).W))
      val channelGroup = RegInit(0.U(bits(laneGroups).W))
      val count = RegInit(0.U(bits(laneGroups * plane + 1).W))
      val logicalBase = (channelGroup * lanes.U + l.U) * plane.U
      val logical = logicalBase + spatial
      if (pipelining && config.MemoryPipelining.LogicConvResultAddresses) {
        Seq(logicalBase, logical).foreach { address =>
          annotate(new ChiselAnnotation { override def toFirrtl: AttributeAnnotation =
            AttributeAnnotation(address.toTarget, "use_dsp = \"no\"") })
        }
      }
      val q = results(i)
      q.io.enq.valid := core.io.out.valid
      q.io.enq.bits.address := LaneTraversal.physical(logical, plan.output.elements, plan.outputStorage, capacity)
      q.io.enq.bits.data := core.io.out.bits.data(0)
      core.io.out.ready := q.io.enq.ready
      when(core.io.out.fire) {
        assert(core.io.out.bits.laneValid(0) && count < (laneGroups * plane).U)
        assert(core.io.out.bits.last === (count === (laneGroups * plane - 1 max 0).U))
        count := count + 1.U
        when(channelGroup === (laneGroups - 1 max 0).U) {
          channelGroup := 0.U; spatial := spatial + 1.U
        }.otherwise { channelGroup := channelGroup + 1.U }
      }
      io.laneInput(l) := fires(l)
      io.laneOutput(l) := core.io.out.fire
      io.laneBusy(l) := core.io.control.busy
      waitTraffic.foreach { t =>
        t.activation(l) := core.io.control.busy && core.io.in.ready && !core.io.in.valid
        t.result(l) := core.io.out.stalled
      }
      StreamChecks.assertStable(core.io.in)
      core
    }
  }
  parameterTraffic.foreach { t =>
    t.weights := PopCount(fires)
    t.biases := Mux(currentTap === 0.U, PopCount(fires), 0.U)
    t.broadcasts := 0.U
    // Each active lane has a dedicated read port. Parameter reads do not arbitrate.
    t.waits := 0.U
  }
  val packetValid = RegInit(false.B)
  val packet = Reg(new BankedWriteRequest(capacity, lanes, width))
  val packed = RegInit(0.U(bits(plan.output.elements + 1).W))
  val replace = !packetValid || io.write.fire
  val mask = VecInit(results.map(_.io.deq.valid))
  when(io.write.fire) { packetValid := false.B }
  when(replace && mask.asUInt.orR && !reset.asBool) {
    packetValid := true.B
    packed := packed + PopCount(mask)
    packet.last := packed +& PopCount(mask) === plan.output.elements.U
    for (l <- 0 until lanes) {
      resultByLane.get(l) match {
        case Some(q) =>
          packet.enable(l) := q.io.deq.valid
          packet.address(l) := q.io.deq.bits.address
          packet.data(l) := q.io.deq.bits.data
        case None =>
          packet.enable(l) := false.B; packet.address(l) := 0.U; packet.data(l) := 0.S
      }
    }
  }
  results.foreach(_.io.deq.ready := replace && !reset.asBool)
  io.write.valid := packetValid && !reset.asBool
  io.write.bits := packet
  val windowsDrained = replayValid.map(v => windows.io.drained && !v && !replayBackValid.get).getOrElse(windows.io.drained)
  io.drained := windowsDrained && packed === plan.output.elements.U && !packetValid &&
    !mask.asUInt.orR && !cores.map(_.io.control.busy).reduce(_ || _)
  StreamChecks.assertStable(io.write)
}
