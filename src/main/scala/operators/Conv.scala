package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import operators.operatorHelper.{MACArray, TensorCollector}
import operators.operatorHelper.StreamTypes._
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

  private def counterWidth(size: Int): Int = math.max(1, log2Ceil(size))

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, activationBitWidth)))
    val out = Decoupled(new TensorBeat(parallelism, accumulatorBitWidth))
  })

  val loadInput :: readParameters :: accumulate :: waitMacResult :: Nil = Enum(4)
  val state = RegInit(loadInput)

  val outputIndex = RegInit(0.U(counterWidth(totalOutputs).W))
  val inChannel = RegInit(0.U(counterWidth(inChannels).W))
  val kernelY = RegInit(0.U(counterWidth(kernelSize).W))
  val kernelX = RegInit(0.U(counterWidth(kernelSize).W))

  val inputCollector = Module(new TensorCollector(totalInputs, parallelism, activationBitWidth))

  inputCollector.io.in.valid := io.in.valid && state === loadInput
  inputCollector.io.in.bits := io.in.bits
  io.in.ready := state === loadInput && inputCollector.io.in.ready

  val inputData = inputCollector.io.data
  val finalOutputBeat = outputIndex +& parallelism.U >= totalOutputs.U

  inputCollector.io.release := state === waitMacResult && io.out.fire && finalOutputBeat

  val weightMem = SyncReadMem(outChannels * inChannels * kernelSize * kernelSize, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outChannels, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))
  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))

  val firstBeat = inChannel === 0.U && kernelY === 0.U && kernelX === 0.U
  val lastBeat = (inChannel === (inChannels - 1).U) &&
                 (kernelY === (kernelSize - 1).U) &&
                 (kernelX === (kernelSize - 1).U)

  for (lane <- 0 until parallelism) {
    val flatIndex = outputIndex +& lane.U
    val validLane = flatIndex < totalOutputs.U
    val safeFlatIndex = Mux(validLane, flatIndex, 0.U)
    val outChannel = safeFlatIndex / outputPlaneSize.U
    val weightAddress = ((outChannel * inChannels.U + inChannel) * kernelSize.U + kernelY) * kernelSize.U + kernelX

    weightRead(lane) := weightMem.read(weightAddress, state === readParameters && validLane).asSInt
    biasRead(lane) := biasMem.read(outChannel, state === readParameters && firstBeat && validLane).asSInt
  }

  when(state === accumulate && firstBeat) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := biasRead(lane)
    }
  }

  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult && io.out.ready
  macArray.io.in.bits.first := firstBeat
  macArray.io.in.bits.last := lastBeat

  for (lane <- 0 until parallelism) {
    val flatOutputIndex = outputIndex +& lane.U
    val validLane = flatOutputIndex < totalOutputs.U
    val safeFlatIndex = Mux(validLane, flatOutputIndex, 0.U)
    val remainder = safeFlatIndex % outputPlaneSize.U
    val outY = remainder / outputWidth.U
    val outX = remainder % outputWidth.U

    val paddedY = outY * stride.U +& kernelY
    val paddedX = outX * stride.U +& kernelX
    val inside = validLane && (paddedY >= padding.U) && (paddedY < (height + padding).U) &&
      (paddedX >= padding.U) && (paddedX < (width + padding).U)
    val inputY = paddedY - padding.U
    val inputX = paddedX - padding.U
    val safeY = Mux(inside, inputY, 0.U)
    val safeX = Mux(inside, inputX, 0.U)
    val flatInputIndex = (inChannel * height.U + safeY) * width.U + safeX

    macArray.io.in.bits.laneValid(lane) := validLane
    macArray.io.in.bits.y(lane) := Mux(validLane, weightRead(lane), 0.S)
    macArray.io.in.bits.x(lane) := Mux(inside, inputData(flatInputIndex), 0.S)

    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := state === waitMacResult && macArray.io.out.valid
  io.out.bits.last := finalOutputBeat

  switch(state) {
    is(loadInput) {
      when(inputCollector.io.complete) {
        outputIndex := 0.U
        inChannel := 0.U
        kernelY := 0.U
        kernelX := 0.U
        state := readParameters
      }
    }

    is(readParameters) {
      state := accumulate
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