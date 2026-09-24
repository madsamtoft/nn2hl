package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import operators.helper.{MACArray, TensorStreamIO}
import memory.PingPongTensorBuffer
import operators.helper.TensorStream.{counterWidth, finalBeat, laneAddress}
import topHelper.DataTypes._

/** Sequential 2D cross-correlation using a configurable MAC array.
 *
 * The input tensor is received as row-major TensorBeat values and stored because
 * convolution requires non-sequential access. Results are emitted immediately
 * in groups of parallelism instead of being collected into a complete tensor.
 */
class Conv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int,
           padding: Int, parallelism: Int, weightFile: String, biasFile: String) extends Module {
  require(inChannels > 0 && outChannels > 0)
  require(height > 0 && width > 0)
  require(kernelSize > 0)
  require(stride > 0)
  require(padding >= 0)
  require(height + 2 * padding >= kernelSize)
  require(width + 2 * padding >= kernelSize)
  require(parallelism > 0)
  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1

  private val totalInputs = inChannels * height * width
  private val outputPlaneSize = outputHeight * outputWidth
  private val totalOutputs = outChannels * outputPlaneSize

  val io = IO(new TensorStreamIO(parallelism, activationBitWidth, accumulatorBitWidth))

  val loadInput :: readParameters :: readInputs :: accumulate :: waitMacResult :: Nil = Enum(5)
  val state = RegInit(loadInput)

  val outputIndex = RegInit(0.U(counterWidth(totalOutputs).W))
  val inChannel = RegInit(0.U(counterWidth(inChannels).W))
  val kernelY = RegInit(0.U(counterWidth(kernelSize).W))
  val kernelX = RegInit(0.U(counterWidth(kernelSize).W))

  val inputCollector = Module(new PingPongTensorBuffer(totalInputs, parallelism, activationBitWidth, parallelism))

  inputCollector.io.in.valid := io.in.valid
  inputCollector.io.in.bits := io.in.bits
  io.in.ready := inputCollector.io.in.ready

  inputCollector.io.readEnable := state === readParameters || state === readInputs
  val finalOutputBeat = finalBeat(outputIndex, parallelism, totalOutputs)

  inputCollector.io.release := state === waitMacResult && io.out.fire && finalOutputBeat

  val weightMem = SyncReadMem(outChannels * inChannels * kernelSize * kernelSize, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outChannels, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))
  // Parameter RAM returns after the first request cycle. Preserve its values
  // if activation reads need extra cycles to resolve stripe conflicts.
  val parametersReturning = RegNext(state === readParameters, false.B)
  val heldWeights = Reg(Vec(parallelism, SInt(weightBitWidth.W)))
  val heldBiases = Reg(Vec(parallelism, SInt(biasBitWidth.W)))
  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))

  val firstBeat = inChannel === 0.U && kernelY === 0.U && kernelX === 0.U
  val lastBeat = (inChannel === (inChannels - 1).U) &&
                 (kernelY === (kernelSize - 1).U) &&
                 (kernelX === (kernelSize - 1).U)

  when(parametersReturning) {
    heldWeights := weightRead
    when(firstBeat) { heldBiases := biasRead }
  }

  for (lane <- 0 until parallelism) {
    val address = laneAddress(outputIndex, lane, totalOutputs)
    val outChannel = address.safeIndex / outputPlaneSize.U
    val weightAddress = ((outChannel * inChannels.U + inChannel) * kernelSize.U + kernelY) * kernelSize.U + kernelX

    weightRead(lane) := weightMem.read(weightAddress, state === readParameters && address.valid).asSInt
    biasRead(lane) := biasMem.read(outChannel, state === readParameters && firstBeat && address.valid).asSInt
  }

  when(state === accumulate && firstBeat) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := Mux(parametersReturning, biasRead(lane), heldBiases(lane))
    }
  }

  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult && io.out.ready
  macArray.io.in.bits.first := firstBeat
  macArray.io.in.bits.last := lastBeat

  for (lane <- 0 until parallelism) {
    val address = laneAddress(outputIndex, lane, totalOutputs)
    val remainder = address.safeIndex % outputPlaneSize.U
    val outY = remainder / outputWidth.U
    val outX = remainder % outputWidth.U

    val paddedY = outY * stride.U +& kernelY
    val paddedX = outX * stride.U +& kernelX
    val inside = address.valid && (paddedY >= padding.U) && (paddedY < (height + padding).U) &&
      (paddedX >= padding.U) && (paddedX < (width + padding).U)
    val inputY = paddedY - padding.U
    val inputX = paddedX - padding.U
    val safeY = Mux(inside, inputY, 0.U)
    val safeX = Mux(inside, inputX, 0.U)
    val flatInputIndex = (inChannel * height.U + safeY) * width.U + safeX

    macArray.io.in.bits.laneValid(lane) := address.valid
    macArray.io.in.bits.y(lane) := Mux(address.valid, Mux(parametersReturning, weightRead(lane), heldWeights(lane)), 0.S)
    inputCollector.io.readAddress(lane) := flatInputIndex
    inputCollector.io.readMask(lane) := inside
    macArray.io.in.bits.x(lane) := inputCollector.io.readData(lane)

    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := state === waitMacResult && macArray.io.out.valid
  io.out.bits.last := finalOutputBeat

  switch(state) {
    is(loadInput) {
      when(inputCollector.io.available) {
        outputIndex := 0.U
        inChannel := 0.U
        kernelY := 0.U
        kernelX := 0.U
        state := readParameters
      }
    }

    is(readParameters) {
      state := Mux(inputCollector.io.readIssuedAll, accumulate, readInputs)
    }

    is(readInputs) {
      when(inputCollector.io.readIssuedAll) { state := accumulate }
    }

    is(accumulate) {
      when(macArray.io.in.fire) {
        when(kernelX === (kernelSize - 1).U) {
          kernelX := 0.U
          when(kernelY === (kernelSize - 1).U) {
            kernelY := 0.U
            when(inChannel === (inChannels - 1).U) {
              inChannel := 0.U
              state := waitMacResult
            }.otherwise {
              inChannel := inChannel + 1.U
              state := readParameters
            }
          }.otherwise {
            kernelY := kernelY + 1.U
            state := readParameters
          }
        }.otherwise {
          kernelX := kernelX + 1.U
          state := readParameters
        }
      }
    }

    is(waitMacResult) {
      when(io.out.fire) {
        when(finalOutputBeat) {
          state := loadInput
        }.otherwise {
          outputIndex := outputIndex + parallelism.U
          inChannel := 0.U
          kernelY := 0.U
          kernelX := 0.U
          state := readParameters
        }
      }
    }
  }
}
