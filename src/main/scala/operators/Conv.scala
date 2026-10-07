package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType
import operators.common.MAC
import interfaces.{TraversalOperatorIO, StreamChecks}
import stream.TensorStream.counterWidth
import config.HardwareConfig._

/** One reused MAC accepts one tap per clock when the destination is ready.
  * The input register aligns activation/flags with synchronous parameter reads.
  * The completed MAC result is consumed while the next window starts.
  */
class Conv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
           padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inChannels > 0 && outChannels > 0 && height > 0 && width > 0)
  require(kernelSize > 0 && stride > 0 && padding >= 0)
  require(height + 2 * padding >= kernelSize && width + 2 * padding >= kernelSize)
  require(parallelism == 1, "Sequential convolution uses one MAC")
  require(activationBitWidth == weightBitWidth)
  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1
  private val planeSize = outputHeight * outputWidth
  private val totalOutputs = outChannels * planeSize
  private val taps = inChannels * kernelSize * kernelSize
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))

  // These counters index parameters only. WindowControl owns activation addresses.
  private val outputIndex = RegInit(0.U(counterWidth(totalOutputs).W))
  private val tapIndex = RegInit(0.U(counterWidth(taps).W))
  private val outputChannel = outputIndex / planeSize.U
  private val weightAddress = outputChannel * taps.U + tapIndex
  val weightMem = SyncReadMem(outChannels * taps, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outChannels, UInt(biasBitWidth.W))
  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  private val operands = Reg(chiselTypeOf(io.in.bits))
  private val operandsValid = RegInit(false.B)
  private val resultValid = RegInit(false.B)
  private val resultLast = RegInit(false.B)
  private val resultLaneValid = RegInit(false.B)
  private val resultBias = RegInit(0.S(biasBitWidth.W))
  private val groupBias = RegInit(0.S(biasBitWidth.W))
  private val step = !resultValid || io.out.ready
  io.in.ready := step
  val weightRead = weightMem.read(weightAddress, io.in.fire).asSInt
  val biasRead = biasMem.read(outputChannel, io.in.fire && io.in.bits.first).asSInt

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
    assert(io.in.bits.last === (tapIndex === (taps - 1).U && outputIndex === (totalOutputs - 1).U), "Incorrect final tensor flag")

    when(io.in.bits.endGroup) {
      tapIndex := 0.U
      outputIndex := Mux(io.in.bits.last, 0.U, outputIndex + 1.U)
    }.otherwise {
      tapIndex := tapIndex + 1.U
    }
  }
  StreamChecks.assertStable(io.out)
}
