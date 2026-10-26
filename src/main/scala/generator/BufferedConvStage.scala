package generator

import chisel3._
import chisel3.util._
import config.{NumericalPrecision, Verification}
import config.HardwareConfig._
import control._
import interfaces._
import memory._
import model._

/** Output-channel groups share a streamed cached activation window. Each lane owns
  * complete reductions and its unique channel-partitioned parameter ROMs.
  * The activation broadcast tracks acceptance separately for every lane.
  */
class BufferedConvStage(model: QuantizedModel, plan: StagePlan, lanes: Int,
                        capacity: Int, width: Int, precision: NumericalPrecision) extends Module {
  require(lanes >= 2 && isPow2(lanes))
  private def bits(n: Int): Int = math.max(1, log2Ceil(n max 1))
  val p = plan.accessPattern.asInstanceOf[Window]
  val node = plan.head.node.asInstanceOf[ConvNode]
  private val plane = p.outputHeight * p.outputWidth
  private val groups = (p.outChannels + lanes - 1) / lanes
  val io = IO(new BankedExecutionStageIO(lanes, capacity, width))
  val waitTraffic = if (Verification.enabled) Some(IO(Output(new LaneWaitTraffic(lanes)))) else None
  val parameterTraffic = if (Verification.enabled) Some(IO(Output(new ConvParameterTraffic(lanes)))) else None
  val windows = Module(new BufferedConvControl(p, lanes, capacity, width, plan.inputStorage, plan.input.bitWidth))
  windows.io.start := io.start
  io.read <> windows.io.read
  windows.io.response <> io.response
  val accepted = RegInit(VecInit(Seq.fill(lanes)(false.B)))
  val fires = Wire(Vec(lanes, Bool()))
  val enabled = VecInit((0 until lanes).map(l => windows.io.group * lanes.U + l.U < p.outChannels.U))
  windows.io.advance := (0 until lanes).map(l => !enabled(l) || accepted(l) || fires(l)).reduce(_ && _)
  for (l <- 0 until lanes) {
    when(windows.io.valid && windows.io.advance) { accepted(l) := false.B }
      .elsewhen(fires(l)) { accepted(l) := true.B }
  }
  class Result extends Bundle {
    val address = UInt(bits(capacity).W)
    val data = SInt(width.W)
  }
  val results = Seq.fill(lanes)(Module(new Queue(new Result, 2)))
  val weights = ConvParameterBanks.partition(model.parameter(node.weight.name).values, p.outChannels, p.taps, lanes)
  val biases = ConvParameterBanks.partition(model.parameter(node.bias.name).values, p.outChannels, 1, lanes)
  val cores = (0 until lanes).map { l =>
    val laneGroups = biases(l).size
    val core = Module(new ExecutionStage(model, plan, 1, precision, externalConv = true))
    core.suggestName(s"lane_$l")
    core.io.control.start := io.start && (laneGroups > 0).B
    core.io.in.valid := windows.io.valid && enabled(l) && !accepted(l)
    core.io.in.bits.data(0) := windows.io.operand
    core.io.in.bits.laneValid(0) := true.B
    core.io.in.bits.first := windows.io.tap === 0.U
    core.io.in.bits.endGroup := windows.io.tap === (p.taps - 1).U
    core.io.in.bits.last := windows.io.position === (plane - 1).U &&
      windows.io.group === (laneGroups - 1 max 0).U && core.io.in.bits.endGroup
    fires(l) := core.io.in.fire
    core.convParameters.get := 0.U.asTypeOf(core.convParameters.get)
    if (laneGroups > 0) {
      val weight = Module(new ParameterMemory(weightBitWidth, weights(l).size,
        LinearParameterBanks.file(weights(l), weightBitWidth, ConvParameterBanks.directory)))
      val bias = Module(new ParameterMemory(biasBitWidth, biases(l).size,
        LinearParameterBanks.file(biases(l), biasBitWidth, ConvParameterBanks.directory)))
      weight.io.clock := clock; bias.io.clock := clock
      weight.io.enable := fires(l)
      weight.io.address := windows.io.group * p.taps.U + windows.io.tap
      bias.io.enable := fires(l) && core.io.in.bits.first
      bias.io.address := windows.io.group
      core.convParameters.get.weight := weight.io.data.asSInt
      core.convParameters.get.bias := bias.io.data.asSInt
      when(fires(l)) { assert(windows.io.group < laneGroups.U) }
    }
    val spatial = RegInit(0.U(bits(plane).W))
    val channelGroup = RegInit(0.U(bits(laneGroups).W))
    val count = RegInit(0.U(bits(laneGroups * plane + 1).W))
    val logical = (channelGroup * lanes.U + l.U) * plane.U + spatial
    results(l).io.enq.valid := core.io.out.valid
    results(l).io.enq.bits.address := LaneTraversal.physical(logical, plan.output.elements, plan.outputStorage, capacity)
    results(l).io.enq.bits.data := core.io.out.bits.data(0)
    core.io.out.ready := results(l).io.enq.ready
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
  parameterTraffic.foreach { t =>
    t.weights := PopCount(fires)
    t.biases := Mux(windows.io.tap === 0.U, PopCount(fires), 0.U)
    t.broadcasts := 0.U
    // Dedicated channel banks never arbitrate parameters; output backpressure
    // is accounted by result waits rather than parameter contention.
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
      packet.enable(l) := mask(l)
      packet.address(l) := results(l).io.deq.bits.address
      packet.data(l) := results(l).io.deq.bits.data
    }
  }
  results.foreach(_.io.deq.ready := replace && !reset.asBool)
  io.write.valid := packetValid && !reset.asBool
  io.write.bits := packet
  io.drained := windows.io.drained && packed === plan.output.elements.U && !packetValid &&
    !mask.asUInt.orR && !cores.map(_.io.control.busy).reduce(_ || _)
  StreamChecks.assertStable(io.write)
}
