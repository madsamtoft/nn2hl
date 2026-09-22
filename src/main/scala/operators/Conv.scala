package operators

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import firrtl.annotations.MemoryLoadFileType

import topHelper.DataTypes._
import operators.operatorHelper.MACArray

/** Sequential 2D cross-correlation using a configurable MAC array.
 *
 * Up to parallelism output elements are computed in parallel.
 * Each MAC is reused across input channels and kernel positions.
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

  val outputPlaneSize = outputHeight * outputWidth
  val totalOutputs = outChannels * outputHeight * outputWidth

  private def counterWidth(size: Int): Int = math.max(1, log2Ceil(size))

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(Vec(inChannels, Vec(height, Vec(width, SInt(activationBitWidth.W))))))
    val out = Decoupled(Vec(outChannels, Vec(outputHeight, Vec(outputWidth, SInt(accumulatorBitWidth.W)))))
  })

  // --------------------------------------------------------------------------
  // State
  // --------------------------------------------------------------------------

  val idle :: readParameters :: accumulate :: waitMacResult :: waitOutput :: Nil = Enum(5)
  val state = RegInit(idle)

  // --------------------------------------------------------------------------
  // Counters
  // --------------------------------------------------------------------------

  val outputIndex = RegInit(0.U(counterWidth(totalOutputs).W))
  val inChannel = RegInit(0.U(counterWidth(inChannels).W))
  val kernelY = RegInit(0.U(counterWidth(kernelSize).W))
  val kernelX = RegInit(0.U(counterWidth(kernelSize).W))

  // --------------------------------------------------------------------------
  // Input / output storage
  // --------------------------------------------------------------------------

  val inputReg = RegInit(0.U.asTypeOf(io.in.bits))
  val outputs = RegInit(0.U.asTypeOf(io.out.bits))

  when(io.in.fire) {
    inputReg := io.in.bits
  }

  io.out.bits := outputs
  io.in.ready := state === idle
  io.out.valid := state === waitOutput

  // --------------------------------------------------------------------------
  // Parameter memories
  // --------------------------------------------------------------------------

  val weightMem = SyncReadMem(outChannels * inChannels * kernelSize * kernelSize, UInt(weightBitWidth.W))
  val biasMem = SyncReadMem(outChannels, UInt(biasBitWidth.W))

  loadMemoryFromFileInline(weightMem, weightFile, MemoryLoadFileType.Hex)
  loadMemoryFromFileInline(biasMem, biasFile, MemoryLoadFileType.Hex)

  val weightRead = Wire(Vec(parallelism, SInt(weightBitWidth.W)))
  val biasRead = Wire(Vec(parallelism, SInt(biasBitWidth.W)))
  val biasReg = Reg(Vec(parallelism, SInt(biasBitWidth.W)))
  val firstBeat = inChannel === 0.U && kernelY === 0.U && kernelX === 0.U
  val lastBeat = inChannel === (inChannels - 1).U && kernelY === (kernelSize - 1).U && kernelX === (kernelSize - 1).U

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

  // --------------------------------------------------------------------------
  // MAC array
  // --------------------------------------------------------------------------

  val macArray = Module(new MACArray(parallelism, activationBitWidth, accumulatorBitWidth))
  macArray.io.in.valid := state === accumulate
  macArray.io.out.ready := state === waitMacResult
  macArray.io.in.bits.first := firstBeat
  macArray.io.in.bits.last := lastBeat

  for (lane <- 0 until parallelism) {
    val flatIndex = outputIndex +& lane.U
    val validLane = flatIndex < totalOutputs.U
    val safeFlatIndex = Mux(validLane, flatIndex, 0.U)
    val outChannel = safeFlatIndex / outputPlaneSize.U
    val remainder = safeFlatIndex % outputPlaneSize.U
    val outY = remainder / outputWidth.U
    val outX = remainder % outputWidth.U

    // ------------------------------------------------------------------------
    // Weight
    // ------------------------------------------------------------------------

    macArray.io.in.bits.laneValid(lane) := validLane
    macArray.io.in.bits.y(lane) := Mux(validLane, weightRead(lane), 0.S)

    // ------------------------------------------------------------------------
    // Input coordinate
    // ------------------------------------------------------------------------

    macArray.io.in.bits.x(lane) := 0.S

    val paddedY = (outY * stride.U) +& kernelY
    val paddedX = (outX * stride.U) +& kernelX
    val inside = validLane && paddedY >= padding.U && paddedY < (height + padding).U && paddedX >= padding.U && paddedX < (width + padding).U
    val inputY = paddedY - padding.U
    val inputX = paddedX - padding.U
    val safeY = Mux(inside, inputY, 0.U)
    val safeX = Mux(inside, inputX, 0.U)

    when(inside) {
      macArray.io.in.bits.x(lane) :=
        inputReg(inChannel)(safeY)(safeX)
    }
  }

  // --------------------------------------------------------------------------
  // Controller
  // --------------------------------------------------------------------------

  switch(state) {
    is(idle) {
      when(io.in.fire) {
        outputIndex := 0.U
        inChannel := 0.U
        kernelY := 0.U
        kernelX := 0.U
        state := readParameters
      }
    }

    // Request weights/biases from SyncReadMem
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
      when(macArray.io.out.fire) {
        for (lane <- 0 until parallelism) {
          val flatIndex = outputIndex +& lane.U
          val validLane = flatIndex < totalOutputs.U
          val safeFlatIndex = Mux(validLane, flatIndex, 0.U)
          val outChannel = safeFlatIndex / outputPlaneSize.U
          val remainder = safeFlatIndex % outputPlaneSize.U
          val outY = remainder / outputWidth.U
          val outX = remainder % outputWidth.U
          when(macArray.io.out.bits.laneValid(lane)) {
            outputs(outChannel)(outY)(outX) := macArray.io.out.bits.data(lane) + biasReg(lane).pad(accumulatorBitWidth)
          }
        }

        val nextOutputIndex = outputIndex +& parallelism.U
        when(nextOutputIndex >= totalOutputs.U) {
          state := waitOutput
        }.otherwise {
          outputIndex := nextOutputIndex
          inChannel := 0.U
          kernelY := 0.U
          kernelX := 0.U
          state := readParameters
        }
      }
    }

    is(waitOutput) {
      when(io.out.fire) {
        state := idle
      }
    }
  }
}