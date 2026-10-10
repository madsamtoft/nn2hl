package operators

import chisel3._
import chisel3.util._
import operators.common.MAC
import interfaces.{TraversalOperatorIO, StreamChecks}
import stream.TensorStream.counterWidth
import config.HardwareConfig._
import memory.ParameterMemory

/** One reused MAC accepts one tap per clock when the destination is ready.
  * The input register aligns activation/flags with synchronous parameter reads.
  * The completed MAC result is consumed while the next window starts.
  */
class Conv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
           padding: Int, weightFile: String, biasFile: String) extends Module {
  require(inChannels > 0 && outChannels > 0 && height > 0 && width > 0)
  require(kernelSize > 0 && stride > 0 && padding >= 0)
  require(height + 2 * padding >= kernelSize && width + 2 * padding >= kernelSize)
  require(activationBitWidth == weightBitWidth)
  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1
  private val planeSize = outputHeight * outputWidth
  private val taps = inChannels * kernelSize * kernelSize
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))

  // These counters index parameters only. WindowControl owns activation addresses.
  private val outputChannel = RegInit(0.U(counterWidth(outChannels).W))
  private val planePosition = RegInit(0.U(counterWidth(planeSize).W))
  private val tapIndex = RegInit(0.U(counterWidth(taps).W))
  private val weightAddress = RegInit(0.U(counterWidth(outChannels * taps).W))
  private val lastPosition = planePosition === (planeSize - 1).U
  val weightMem = Module(new ParameterMemory(weightBitWidth, outChannels * taps, weightFile))
  val biasMem = Module(new ParameterMemory(biasBitWidth, outChannels, biasFile))
  weightMem.io.clock := clock
  biasMem.io.clock := clock

  private val operands = Reg(chiselTypeOf(io.in.bits))
  private val operandsValid = RegInit(false.B)
  private val resultValid = RegInit(false.B)
  private val resultLast = RegInit(false.B)
  private val resultLaneValid = RegInit(false.B)
  private val resultBias = RegInit(0.S(biasBitWidth.W))
  private val groupBias = RegInit(0.S(biasBitWidth.W))
  private val step = !resultValid || io.out.ready
  io.in.ready := step
  weightMem.io.enable := io.in.fire
  weightMem.io.address := weightAddress
  biasMem.io.enable := io.in.fire && io.in.bits.first
  biasMem.io.address := outputChannel
  val weightRead = weightMem.io.data.asSInt
  val biasRead = biasMem.io.data.asSInt

  // Preserve a parameter response if output backpressure freezes its operand.
  private val parametersHeld = RegInit(false.B)
  private val savedWeight = Reg(SInt(weightBitWidth.W))
  private val savedBias = Reg(SInt(biasBitWidth.W))
  when(operandsValid && !step && !parametersHeld) {
    savedWeight := weightRead
    savedBias := biasRead
    parametersHeld := true.B
  }
  private val weight = Mux(parametersHeld, savedWeight, weightRead)
  private val bias = Mux(parametersHeld, savedBias, biasRead)
  val mac = Module(new MAC(activationBitWidth, accumulatorBitWidth))
  mac.io.xInput := operands.data(0)
  mac.io.yInput := weight
  mac.io.first := operands.first
  mac.io.enable := step && operandsValid && operands.laneValid(0)

  io.out.valid := resultValid
  io.out.bits.data(0) := mac.io.result + resultBias.pad(accumulatorBitWidth)
  io.out.bits.laneValid(0) := resultLaneValid
  io.out.bits.last := resultLast

  when(step) {
    parametersHeld := false.B
    operandsValid := io.in.fire

    when(io.in.fire) {
      operands := io.in.bits
    }

    resultValid := operandsValid && operands.endGroup

    when(operandsValid) {
      when(operands.first) {
        groupBias := bias
      }

      when(operands.endGroup) {
        resultBias := Mux(operands.first, bias, groupBias)
        resultLaneValid := operands.laneValid(0)
        resultLast := operands.last
      }
    }
  }

  when(io.in.fire) {
    assert(io.in.bits.laneValid(0), "Convolution tap must have one valid lane")
    assert(io.in.bits.first === (tapIndex === 0.U), "Incorrect first tap flag")
    assert(io.in.bits.endGroup === (tapIndex === (taps - 1).U), "Incorrect final tap flag")
    assert(io.in.bits.last === (tapIndex === (taps - 1).U && lastPosition && outputChannel === (outChannels - 1).U), "Incorrect final tensor flag")

    // The current register value launches this read. Prepare the next address
    // at the same edge: reuse the kernel within a plane, continue into the next
    // channel, or restart the tensor. Constant arithmetic stays before the
    // register, never between its output and the synchronous parameter memory.
    when(io.in.bits.last) {
      weightAddress := 0.U
    }.elsewhen(io.in.bits.endGroup && !lastPosition) {
      weightAddress := weightAddress - (taps - 1).U
    }.otherwise {
      weightAddress := weightAddress + 1.U
    }

    when(io.in.bits.endGroup) {
      tapIndex := 0.U
      planePosition := Mux(lastPosition, 0.U, planePosition + 1.U)
      when(lastPosition) {
        outputChannel := Mux(io.in.bits.last, 0.U, outputChannel + 1.U)
      }
    }.otherwise {
      tapIndex := tapIndex + 1.U
    }
  }
  StreamChecks.assertStable(io.out)
}
