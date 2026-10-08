package operators

import chisel3._
import chisel3.util._
import config.HardwareConfig._
import control._
import generator.MemoryHandler
import interfaces._

object MemoryHarness {
  class ConvMemoryHarness(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                          padding: Int, weightFile: String, biasFile: String) extends Module {
    val io = IO(new TensorStreamIO(1, activationBitWidth, accumulatorBitWidth))

    val pattern = Window(inChannels, outChannels, height, width, kernelSize, stride, padding)
    val storage = Module(new OperatorStorage(pattern, pattern.outputs, activationBitWidth, accumulatorBitWidth))
    val conv = Module(new Conv(inChannels, outChannels, height, width, kernelSize, stride, padding, weightFile, biasFile))

    storage.io.in <> io.in
    val taps = Wire(new TraversalStreamPort(1, activationBitWidth))
    val results = Wire(new TensorStreamPort(1, accumulatorBitWidth))
    conv.io.in <> taps
    results <> conv.io.out
    storage.io.taps <> taps
    storage.io.results <> results
    io.out <> storage.io.out
  }

  class LinearMemoryHarness(inFeatures: Int, outFeatures: Int, weightFile: String,
                            biasFile: String) extends Module {

    val io = IO(new TensorStreamIO(1, activationBitWidth, accumulatorBitWidth))

    val storage = Module(new OperatorStorage(Sequential(Seq(inFeatures), broadcastOutputs = Some(outFeatures)), outFeatures, activationBitWidth, accumulatorBitWidth))
    val linear = Module(new Linear(inFeatures, outFeatures, weightFile, biasFile))
    storage.io.in <> io.in
    linear.io.in <> storage.io.taps
    storage.io.results <> linear.io.out
    io.out <> storage.io.out
  }

  class MaxPoolMemoryHarness(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int],
                             bitWidth: Int) extends Module {
    require(inputShape.nonEmpty)

    val io = IO(new TensorStreamIO(1, bitWidth, bitWidth))

    val pattern = PoolWindow(inputShape, kernelShape, strides, pads, bitWidth)
    val storage = Module(new OperatorStorage(pattern, pattern.outputs, bitWidth, bitWidth))
    val maxPool = Module(new MaxPool(bitWidth))
    storage.io.in <> io.in
    maxPool.io.in <> storage.io.taps
    storage.io.results <> maxPool.io.out
    io.out <> storage.io.out
  }

  class SoftmaxMemoryHarness(inputShape: Seq[Int], axis: Int, inputWidth: Int, outputWidth: Int,
                             inputScale: Double, outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
    require(inputShape.nonEmpty)
    require(axis >= 0 && axis < inputShape.length)

    val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))

    val storage = Module(new OperatorStorage(Sequential(inputShape, axis = Some(axis), passes = 3, finalFlatPass = true), inputShape.product, inputWidth, outputWidth))
    val softmax = Module(new Softmax(inputShape, axis, 1, inputWidth, outputWidth, inputScale, outputScale, outputZeroPoint, fractionalBits))
    storage.io.in <> io.in
    softmax.io.in <> storage.io.taps
    storage.io.results <> softmax.io.out
    io.out <> storage.io.out
  }
}

/** Test wiring around the actual shared memory handler, never a mock read wrapper. */
object HandlerHarness {
  def defaults(handler: MemoryHandler): Unit = {
    handler.io.load.active := false.B
    handler.io.load.stream.valid := false.B
    handler.io.load.stream.bits := 0.U.asTypeOf(handler.io.load.stream.bits)
    handler.io.writeConfig.start := false.B
    handler.io.writeConfig.length := 1.U
    handler.io.writeConfig.addressed := false.B
    handler.io.read.start := false.B
    handler.io.read.request := 0.U.asTypeOf(handler.io.read.request)
    handler.io.read.out.ready := false.B
    handler.io.write.stream.valid := false.B
    handler.io.write.stream.bits := 0.U.asTypeOf(handler.io.write.stream.bits)
    handler.io.write.address := 0.U
    handler.io.resetTensor := false.B
  }

  def descriptor(pattern: AccessPattern, start: Bool, advance: Bool,
                 capacity: Int, width: Int): TraversalRequest = {
    val tap = Wire(new TraversalRequest(1, capacity, width))
    tap := 0.U.asTypeOf(tap)
    def scalar(address: UInt, valid: Bool, padding: Bool, first: Bool,
               end: Bool, last: Bool, fill: BigInt): Unit = {
      tap.address(0) := address
      tap.enable(0) := valid && !padding
      tap.laneValid(0) := valid
      tap.first := first
      tap.endGroup := end
      tap.last := last
      tap.paddingValue := fill.S(width.W)
    }
    val packed = Wire(new ReadLayout(capacity))
    packed := 0.U.asTypeOf(packed)
    packed.channelElements := 1.U
    packed.channelStride := 1.U
    pattern match {
      case p: Window =>
        val c = Module(new WindowControl(WindowLimits(Seq(p)), capacity, physicalLayout = true))
        WindowConfig.assign(c.io.config, p)
        c.io.inputLayout.get := packed
        c.io.start := start
        c.io.advance := advance
        c.io.outputAdvance := false.B
        scalar(c.io.address, c.io.valid, c.io.padding, c.io.first, c.io.endGroup, c.io.last, 0)
      case p: PoolWindow =>
        val c = Module(new PoolControl(p, capacity, physicalLayout = true))
        c.io.inputLayout.get := packed
        c.io.start := start
        c.io.advance := advance
        scalar(c.io.address, c.io.valid, c.io.padding, c.io.first, c.io.endGroup, c.io.last,
          -(BigInt(1) << (p.bitWidth - 1)))
      case p: Sequential =>
        val c = Module(new SequentialTraversal(p, 1, capacity, width, physicalLayout = true))
        c.io.inputLayout.get := packed
        c.io.start := start
        c.io.advance := advance
        tap := c.io.request
    }
    tap
  }
}

/** Fill A, compute into B, then drain B. Each standalone operator uses real A/B RAM. */
class OperatorStorage(pattern: AccessPattern, outputElements: Int,
                      inputWidth: Int, outputWidth: Int) extends Module {
  val capacity = math.max(pattern.elements, outputElements)
  val storageWidth = math.max(inputWidth, outputWidth)
  val io = IO(new Bundle {
    val in = Flipped(new TensorStreamPort(1, inputWidth))
    val taps = new TraversalStreamPort(1, inputWidth)
    val results = Flipped(new TensorStreamPort(1, outputWidth))
    val out = new TensorStreamPort(1, outputWidth)
  })
  val load :: launch :: execute :: launchDrain :: drain :: Nil = Enum(5)
  val state = RegInit(load)
  val handler = Module(new MemoryHandler(capacity, storageWidth, pattern.elements))
  HandlerHarness.defaults(handler)
  handler.io.load.active := state === load
  handler.io.load.stream.valid := io.in.valid
  handler.io.load.stream.bits := io.in.bits
  io.in.ready := handler.io.load.stream.ready
  handler.io.writeConfig.start := state === launch
  handler.io.writeConfig.length := outputElements.U
  handler.io.read.start := state === launch || state === launchDrain
  val inputTap = HandlerHarness.descriptor(pattern, state === launch,
    handler.io.read.advance && state === execute, capacity, storageWidth)
  val drainTap = HandlerHarness.descriptor(Sequential(Seq(outputElements)), state === launchDrain,
    handler.io.read.advance && state === drain, capacity, storageWidth)
  handler.io.read.request := Mux(state === drain, drainTap, inputTap)
  io.taps.valid := state === execute && handler.io.read.out.valid
  io.taps.bits := handler.io.read.out.bits
  handler.io.read.out.ready := Mux(state === drain, io.out.ready, state === execute && io.taps.ready)
  handler.io.write.stream.valid := state === execute && io.results.valid
  handler.io.write.stream.bits := io.results.bits
  io.results.ready := state === execute && handler.io.write.stream.ready
  io.out.valid := state === drain && handler.io.read.out.valid
  io.out.bits.data := handler.io.read.out.bits.data
  io.out.bits.laneValid := handler.io.read.out.bits.laneValid
  io.out.bits.last := handler.io.read.out.bits.last
  val finished = io.out.fire && io.out.bits.last
  handler.io.resetTensor := finished
  when(io.in.fire && io.in.bits.last) { state := launch }
  when(state === launch) { state := execute }
  when(state === execute && handler.io.write.completed) { state := launchDrain }
  when(state === launchDrain) { state := drain }
  when(finished) { state := load }
}
