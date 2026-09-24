package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import operators.common.MACArray
import memory.TensorMemoryReadIO
import stream.TensorStream.{counterWidth, finalBeat, laneAddress}
import stream.TensorTransfer
import config.HardwareConfig._
/** Sequential 2D cross-correlation using a configurable MAC array.
 *
 * Input activations are read from an external TensorMemory. Conv generates
 * logical tensor addresses for the current kernel position and waits until
 * the requested elements are available.
 *
 * TensorMemory has a fixed one-cycle read latency.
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

  val io = IO(new Bundle {
    val in = new TensorMemoryReadIO(parallelism, totalInputs, activationBitWidth)
    val out = Decoupled(new TensorTransfer(parallelism, accumulatorBitWidth))
  })

  val readOperands :: accumulate :: waitMacResult :: Nil = Enum(3)
  val state = RegInit(readOperands)

  val outputIndex = RegInit(0.U(counterWidth(totalOutputs).W))
  val inChannel = RegInit(0.U(counterWidth(inChannels).W))
  val kernelY = RegInit(0.U(counterWidth(kernelSize).W))
  val kernelX = RegInit(0.U(counterWidth(kernelSize).W))

  val finalOutputBeat = finalBeat(outputIndex, parallelism, totalOutputs)
  val firstAcc = (inChannel === 0.U) && (kernelY === 0.U) && (kernelX === 0.U)
  val lastAcc = (inChannel === (inChannels - 1).U) &&
                (kernelY === (kernelSize - 1).U) &&
                (kernelX === (kernelSize - 1).U)

  // Keep requesting the current kernel position until TensorMemory says that all enabled addresses have already been written.
  io.in.request := state === readOperands
  val readFire = io.in.request && io.in.ready
  io.in.release := (state === waitMacResult) && io.out.fire && finalOutputBeat

  // Parameter memories.
  val weightMem = SyncReadMem(outChannels * inChannels * kernelSize * kernelSize, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outChannels, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))
  val biasReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(biasBitWidth.W))))
  val laneValid = Wire(Vec(parallelism, Bool()))

  /* Generate logical tensor addresses. TensorMemory itself handles:
   *     logical address -> RAM word address
   *     logical address -> element offset
   *     RAM selection
   *     availability checking
   */
  for (lane <- 0 until parallelism) {
    val address = laneAddress(outputIndex, lane, totalOutputs)
    val outChannel = address.safeIndex / outputPlaneSize.U
    val remainder = address.safeIndex % outputPlaneSize.U
    val outY = remainder / outputWidth.U
    val outX = remainder % outputWidth.U
    val paddedY = outY * stride.U +& kernelY
    val paddedX = outX * stride.U +& kernelX
    val inside = address.valid &&
      (paddedY >= padding.U) && (paddedY < (height + padding).U) &&
      (paddedX >= padding.U) && (paddedX < (width + padding).U)
    val inputY = paddedY - padding.U
    val inputX = paddedX - padding.U
    val safeY = Mux(inside, inputY, 0.U)
    val safeX = Mux(inside, inputX, 0.U)
    val inputAddress = (inChannel * height.U + safeY) * width.U + safeX
    laneValid(lane) := address.valid

    io.in.address(lane) := inputAddress

    // Padding locations are disabled. TensorMemory returns zero for disabled lanes.
    io.in.enable(lane) := address.valid && inside

    // Parameter reads are performed only when TensorMemory accepts the corresponding activation request.
    val weightAddress = ((outChannel * inChannels.U + inChannel) * kernelSize.U + kernelY) * kernelSize.U + kernelX
    weightRead(lane) := weightMem.read(weightAddress, readFire && address.valid).asSInt
    biasRead(lane) := biasMem.read(outChannel, readFire && firstAcc && address.valid).asSInt
  }

  when(state === accumulate && firstAcc) {
    for (lane <- 0 until parallelism) {
      biasReg(lane) := biasRead(lane)
    }
  }

  // MAC array
  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult && io.out.ready
  macArray.io.in.bits.first := firstAcc
  macArray.io.in.bits.last := lastAcc

  for (lane <- 0 until parallelism) {
    macArray.io.in.bits.laneValid(lane) := laneValid(lane)
    macArray.io.in.bits.x(lane) := io.in.data(lane)
    macArray.io.in.bits.y(lane) := Mux(laneValid(lane), weightRead(lane), 0.S)
    io.out.bits.data(lane) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
    io.out.bits.laneValid(lane) := macArray.io.out.bits.laneValid(lane)
  }

  io.out.valid := state === waitMacResult && macArray.io.out.valid
  io.out.bits.last := finalOutputBeat

  // Controller
  switch(state) {
    // Hold the same addresses until TensorMemory has received all of the required elements.
    is(readOperands) {
      when(readFire) {
        state := accumulate
      }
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
              state := readOperands
            }
          }.otherwise {
            kernelY := kernelY + 1.U
            state := readOperands
          }
        }.otherwise {
          kernelX := kernelX + 1.U
          state := readOperands
        }
      }
    }

    // MACArray holds the completed output until the downstream module accepts it.
    is(waitMacResult) {
      when(io.out.fire) {

        when(finalOutputBeat) {
          outputIndex := 0.U
          inChannel := 0.U
          kernelY := 0.U
          kernelX := 0.U
          state := readOperands

        }.otherwise {
          outputIndex := outputIndex + parallelism.U
          inChannel := 0.U
          kernelY := 0.U
          kernelX := 0.U
          state := readOperands
        }
      }
    }
  }
}