package generator

import chisel3._
import chisel3.util._
import config.{NumericalPrecision, Verification}
import control._
import interfaces._
import memory._
import model._

object BankedExecutionStage {
  def parallel(stage: StagePlan): Boolean = stage.head.node match {
    case _: SoftmaxNode => false
    case _: ConvNode | _: LinearNode | _: MaxPoolNode | _: ReLUNode | _: RequantizeNode | _: TanhNode | _: FlattenNode | _: ReshapeNode => true
    case _ => false
  }
  def lanes(stage: StagePlan, requested: Int): Int = if (parallel(stage)) requested else 1
}

class LaneWaitTraffic(p: Int) extends Bundle {
  val activation = Vec(p, Bool())
  val result = Vec(p, Bool())
}

class BankedExecutionStageIO(parallelism: Int, capacity: Int, width: Int) extends Bundle {
  val start = Input(Bool())
  val read = new StreamPort(new BankedReadRequest(capacity, parallelism, width, 8))
  val response = Flipped(new StreamPort(new BankedReadResponse(parallelism, width, 8)))
  val write = new StreamPort(new BankedWriteRequest(capacity, parallelism, width))
  val drained = Output(Bool())
  val laneInput = Output(Vec(parallelism, Bool()))
  val laneOutput = Output(Vec(parallelism, Bool()))
  val laneBusy = Output(Vec(parallelism, Bool()))
}

/** Scalar chains own arithmetic; this stage owns traversal, activation credits,
  * logical result identities and addressed output queues. drained means enqueue
  * and operator drain, NOT physical commit. The executor supplies that barrier.
  */
class DirectBankedExecutionStage(model: QuantizedModel, plan: StagePlan, parallelism: Int,
                           capacity: Int, width: Int, precision: NumericalPrecision) extends Module {
  require(parallelism > 0 && isPow2(parallelism))
  val executionLanes = BankedExecutionStage.lanes(plan, parallelism)
  val io = IO(new BankedExecutionStageIO(parallelism, capacity, width))
  val dispatcher = Module(new BankedReadDispatcher(capacity, parallelism, width))
  val started = RegInit(false.B)
  when(io.start) { started := true.B }
  io.read <> dispatcher.io.read
  dispatcher.io.response <> io.response
  dispatcher.io.requests := 0.U.asTypeOf(dispatcher.io.requests)
  io.laneInput := VecInit(Seq.fill(parallelism)(false.B))
  io.laneOutput := VecInit(Seq.fill(parallelism)(false.B))
  io.laneBusy := VecInit(Seq.fill(parallelism)(false.B))
  val waitTraffic = if (Verification.enabled) Some(IO(Output(new LaneWaitTraffic(parallelism)))) else None
  waitTraffic.foreach(t => t := 0.U.asTypeOf(t))
  for (l <- executionLanes until parallelism) dispatcher.io.operands(l).ready := false.B

  class AddressedResult extends Bundle {
    val address = UInt(math.max(1, log2Ceil(capacity)).W)
    val data = SInt(width.W)
  }
  val results = Seq.fill(executionLanes)(Module(new Queue(new AddressedResult, 2)))
  val convDelivery = plan.head.node match {
    case n: ConvNode if BankedExecutionStage.parallel(plan) => Some(Module(new ConvParameterDelivery(plan.accessPattern.asInstanceOf[Window],
      parallelism, model.parameter(n.weight.name).values, model.parameter(n.bias.name).values)))
    case _ => None
  }
  val parameterTraffic = if (Verification.enabled) Some(IO(Output(new ConvParameterTraffic(parallelism)))) else None
  parameterTraffic.foreach { t =>
    t := 0.U.asTypeOf(t)
    convDelivery.foreach(d => t := d.traffic.get)
  }
  val cores = (0 until executionLanes).map { lane =>
    val linearLane = plan.head.node match {
      case _: LinearNode => Some(LinearLane(lane, parallelism))
      case _ => None
    }
    val core = Module(new ExecutionStage(model, plan, 1, precision, linearLane, convDelivery.nonEmpty))
    core.suggestName(s"lane_$lane")
    val work = if (BankedExecutionStage.parallel(plan))
      plan.laneWork(lane, parallelism)
      else LaneWork(0, 1, plan.output.elements)
    val assigned = work.outputs
    core.io.control.start := io.start && (assigned > 0).B
    convDelivery match {
      case Some(delivery) =>
        delivery.io.in(lane) <> dispatcher.io.operands(lane)
        core.io.in <> delivery.io.out(lane)
        core.convParameters.get := delivery.io.parameters(lane)
      case None =>
        core.io.in <> dispatcher.io.operands(lane)
    }
    io.laneInput(lane) := core.io.in.fire
    io.laneOutput(lane) := core.io.out.fire
    io.laneBusy(lane) := core.io.control.busy
    waitTraffic.foreach { t =>
      t.activation(lane) := core.io.control.busy && core.io.in.ready && !dispatcher.io.operands(lane).valid
      t.result(lane) := core.io.out.stalled
    }

    if (BankedExecutionStage.parallel(plan)) {
      val traversal = Module(new LaneTraversal(plan.accessPattern, plan.output.elements,
        lane, parallelism, capacity, width, plan.inputStorage))
      traversal.io.start := io.start
      traversal.io.advance := dispatcher.io.advance(lane)
      dispatcher.io.requests(lane) := traversal.io.request
    } else {
      // Compile-time fallback retains the original scalar traversal while using
      // the shared bank fabric and reserved responses.
      val tap = Wire(new TraversalRequest(1, capacity, width))
      plan.accessPattern match {
        case p: Window =>
          val traversal = Module(new WindowControl(WindowLimits(Seq(p)), capacity, width))
          WindowConfig.assign(traversal.io.config, p,
            plan.inputStorage.channelStride(plan.head.input.shape).getOrElse(p.height * p.width))
          traversal.io.traversal.start := io.start
          traversal.io.traversal.advance := dispatcher.io.advance(lane)
          traversal.io.output.advance := core.io.out.fire
          tap := traversal.io.traversal.request
        case p: Sequential =>
          val traversal = Module(new SequentialTraversal(p, 1, capacity, width, staticLayout = plan.inputStorage))
          traversal.io.start := io.start
          traversal.io.advance := dispatcher.io.advance(lane)
          tap := traversal.io.request
        case _ => throw new IllegalArgumentException(s"Unsupported scalar fallback: ${plan.head.node.nodeType}")
      }
      // Legacy traversal descriptors wrap after last; explicitly fence them.
      val ended = RegInit(false.B)
      when(io.start) { ended := false.B }
      when(dispatcher.io.advance(lane) && tap.last) { ended := true.B }
      dispatcher.io.requests(lane) := tap
      dispatcher.io.requests(lane).laneValid(0) := tap.laneValid(0) && !ended
    }
    // Legacy SequentialTraversal is combinationally valid even before start.
    // Do not reserve its reset address on the same edge that resets traversal.
    when(!started) { dispatcher.io.requests(lane).laneValid(0) := false.B }

    val position = RegInit(work.firstOutput.U(math.max(1, log2Ceil(plan.output.elements + parallelism)).W))
    val count = RegInit(0.U(math.max(1, log2Ceil(plan.output.elements + 1)).W))
    val q = results(lane)
    q.io.enq.valid := core.io.out.valid
    q.io.enq.bits.address := LaneTraversal.physical(position, plan.output.elements, plan.outputStorage, capacity)
    q.io.enq.bits.data := core.io.out.bits.data(0)
    core.io.out.ready := q.io.enq.ready
    when(core.io.out.fire) {
      assert(core.io.out.bits.laneValid(0) && count < assigned.U)
      assert(core.io.out.bits.last === (count === (assigned - 1 max 0).U), "Lane-local final result mismatch")
      position := position + work.outputStride.U
      count := count + 1.U
    }
    core
  }

  val packetValid = RegInit(false.B)
  val packet = Reg(new BankedWriteRequest(capacity, parallelism, width))
  val packed = RegInit(0.U(math.max(1, log2Ceil(plan.output.elements + 1)).W))
  val replace = !packetValid || io.write.fire
  val mask = VecInit(results.map(_.io.deq.valid))
  val capture = replace && mask.asUInt.orR && !reset.asBool
  when(io.write.fire) { packetValid := false.B }
  when(capture) {
    packetValid := true.B
    packed := packed + PopCount(mask)
    packet.last := packed +& PopCount(mask) === plan.output.elements.U
    for (l <- 0 until parallelism) {
      if (l < executionLanes) {
        packet.enable(l) := results(l).io.deq.valid
        packet.address(l) := results(l).io.deq.bits.address
        packet.data(l) := results(l).io.deq.bits.data
      } else {
        packet.enable(l) := false.B; packet.address(l) := 0.U; packet.data(l) := 0.S
      }
    }
  }
  results.foreach(_.io.deq.ready := replace && !reset.asBool)
  io.write.valid := packetValid && !reset.asBool
  io.write.bits := packet
  io.drained := packed === plan.output.elements.U && !packetValid && !dispatcher.io.busy &&
    !cores.map(_.io.control.busy).reduce(_ || _) && !mask.asUInt.orR
  StreamChecks.assertStable(io.write)
}

/** Select buffered output-channel scheduling for banked Conv; other operators
  * retain their scalar-lane traversal. P=1 never enters this boundary.
  */
class BankedExecutionStage(model: QuantizedModel, plan: StagePlan, parallelism: Int,
                           capacity: Int, width: Int, precision: NumericalPrecision) extends Module {
  val io = IO(new BankedExecutionStageIO(parallelism, capacity, width))
  val waitTraffic = if (Verification.enabled) Some(IO(Output(new LaneWaitTraffic(parallelism)))) else None
  val parameterTraffic = if (Verification.enabled) Some(IO(Output(new ConvParameterTraffic(parallelism)))) else None
  if (parallelism > 1 && plan.head.node.isInstanceOf[ConvNode]) {
    val stage = Module(new BufferedConvStage(model, plan, parallelism, capacity, width, precision))
    io <> stage.io
    waitTraffic.foreach(_ := stage.waitTraffic.get)
    parameterTraffic.foreach(_ := stage.parameterTraffic.get)
  } else {
    val stage = Module(new DirectBankedExecutionStage(model, plan, parallelism, capacity, width, precision))
    io <> stage.io
    waitTraffic.foreach(_ := stage.waitTraffic.get)
    parameterTraffic.foreach(_ := stage.parameterTraffic.get)
  }
}
