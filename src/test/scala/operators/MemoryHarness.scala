package operators

import chisel3._
import chisel3.util._
import config.HardwareConfig._
import control._
import generator.MemoryHandler
import interfaces._

object MemoryHarness {
  class ConvMemoryHarness(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
                          padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
    val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

    val pattern = Window(inChannels, outChannels, height, width, kernelSize, stride, padding)
    val storage = Module(new OperatorStorage(pattern, pattern.outputs, activationBitWidth, accumulatorBitWidth))
    require(parallelism == 1)
    val conv = Module(new Conv(inChannels, outChannels, height, width, kernelSize, stride, padding, parallelism, weightFile, biasFile))

    storage.io.in <> io.in
    val taps = Wire(new TraversalStreamPort(1, activationBitWidth))
    val results = Wire(new TensorStreamPort(1, accumulatorBitWidth))
    conv.io.in <> taps
    results <> conv.io.out
    storage.io.taps <> taps
    storage.io.results <> results
    io.out <> storage.io.out
  }

  class LinearMemoryHarness(inFeatures: Int, outFeatures: Int, parallelism: Int, weightFile: String,
                            biasFile: String) extends Module {

    val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

    require(parallelism == 1)
    val storage = Module(new OperatorStorage(Sequential(Seq(inFeatures), broadcastOutputs = Some(outFeatures)), outFeatures, activationBitWidth, accumulatorBitWidth))
    val linear = Module(new Linear(inFeatures, outFeatures, parallelism, weightFile, biasFile))
    storage.io.in <> io.in
    linear.io.in <> storage.io.taps
    storage.io.results <> linear.io.out
    io.out <> storage.io.out
  }

  class MaxPoolMemoryHarness(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int],
                             parallelism: Int, bitWidth: Int) extends Module {
    require(inputShape.nonEmpty)

    val io = IO(new TensorStreamIO(parallelism, bitWidth, bitWidth))

    require(parallelism == 1)
    val pattern = PoolWindow(inputShape, kernelShape, strides, pads, bitWidth)
    val storage = Module(new OperatorStorage(pattern, pattern.outputs, bitWidth, bitWidth))
    val maxPool = Module(new MaxPool(parallelism, bitWidth))
    storage.io.in <> io.in
    maxPool.io.in <> storage.io.taps
    storage.io.results <> maxPool.io.out
    io.out <> storage.io.out
  }

  class SoftmaxMemoryHarness(inputShape: Seq[Int], axis: Int, parallelism: Int, inputWidth: Int, outputWidth: Int,
                             inputScale: Double, outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
    require(inputShape.nonEmpty)
    require(axis >= 0 && axis < inputShape.length)

    val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

    require(parallelism == 1)
    val storage = Module(new OperatorStorage(Sequential(inputShape, axis = Some(axis), passes = 3, finalFlatPass = true), inputShape.product, inputWidth, outputWidth))
    val softmax = Module(new Softmax(inputShape, axis, parallelism, inputWidth, outputWidth, inputScale, outputScale, outputZeroPoint, fractionalBits))
    storage.io.in <> io.in
    softmax.io.in <> storage.io.taps
    storage.io.results <> softmax.io.out
    io.out <> storage.io.out
  }
}

/** Test wiring around the actual shared memory handler, never a mock read wrapper. */
object HandlerHarness {
  def defaults(handler: MemoryHandler): Unit = {
    handler.io.loading := false.B
    handler.io.load.valid := false.B
    handler.io.load.bits := 0.U.asTypeOf(handler.io.load.bits)
    handler.io.startOperation := false.B
    handler.io.outputLength := 1.U
    handler.io.addressedOutput := false.B
    handler.io.startRead := false.B
    handler.io.descriptor := 0.U.asTypeOf(handler.io.descriptor)
    handler.io.read.ready := false.B
    handler.io.write.valid := false.B
    handler.io.write.bits := 0.U.asTypeOf(handler.io.write.bits)
    handler.io.writeAddress := 0.U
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
  handler.io.loading := state === load
  handler.io.load.valid := io.in.valid
  handler.io.load.bits := io.in.bits
  io.in.ready := handler.io.load.ready
  handler.io.startOperation := state === launch
  handler.io.outputLength := outputElements.U
  handler.io.startRead := state === launch || state === launchDrain
  val inputTap = HandlerHarness.descriptor(pattern, state === launch,
    handler.io.readAdvance && state === execute, capacity, storageWidth)
  val drainTap = HandlerHarness.descriptor(Sequential(Seq(outputElements)), state === launchDrain,
    handler.io.readAdvance && state === drain, capacity, storageWidth)
  handler.io.descriptor := Mux(state === drain, drainTap, inputTap)
  io.taps.valid := state === execute && handler.io.read.valid
  io.taps.bits := handler.io.read.bits
  handler.io.read.ready := Mux(state === drain, io.out.ready, state === execute && io.taps.ready)
  handler.io.write.valid := state === execute && io.results.valid
  handler.io.write.bits := io.results.bits
  io.results.ready := state === execute && handler.io.write.ready
  io.out.valid := state === drain && handler.io.read.valid
  io.out.bits.data := handler.io.read.bits.data
  io.out.bits.laneValid := handler.io.read.bits.laneValid
  io.out.bits.last := handler.io.read.bits.last
  val finished = io.out.fire && io.out.bits.last
  handler.io.resetTensor := finished
  when(io.in.fire && io.in.bits.last) { state := launch }
  when(state === launch) { state := execute }
  when(state === execute && handler.io.completed) { state := launchDrain }
  when(state === launchDrain) { state := drain }
  when(finished) { state := load }
}
