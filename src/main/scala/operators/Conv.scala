package operators

import chisel3._
import chisel3.util._

import topHelper.DataTypes._
import operators.operatorHelper.MAC

/** Sequential 2D cross-correlation using a configurable MAC array.
 *
 * Up to macCount output elements are computed in parallel.
 * Each MAC is reused across input channels and kernel positions.
 */
class Conv(inChannels: Int, outChannels: Int, height: Int, width: Int, kernelSize: Int, stride: Int = 1,
           padding: Int = 0, macCount: Int = 1) extends Module {
  require(inChannels > 0 && outChannels > 0)
  require(height > 0 && width > 0)
  require(kernelSize > 0)
  require(stride > 0)
  require(padding >= 0)
  require(height + 2 * padding >= kernelSize)
  require(width + 2 * padding >= kernelSize)
  require(macCount > 0)

  require(activationBitWidth == weightBitWidth, "MAC currently requires equal activation and weight widths")

  val outputHeight = (height + 2 * padding - kernelSize) / stride + 1
  val outputWidth = (width + 2 * padding - kernelSize) / stride + 1

  val outputPlaneSize = outputHeight * outputWidth
  val totalOutputs = outChannels * outputHeight * outputWidth

  private def counterWidth(size: Int): Int = math.max(1, log2Ceil(size))

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(Vec(inChannels, Vec(height, Vec(width, SInt(activationBitWidth.W))))))
    val weights = Input(Vec(outChannels, Vec(inChannels, Vec(kernelSize, Vec(kernelSize, SInt(weightBitWidth.W))))))
    val bias = Input(Vec(outChannels, SInt(biasBitWidth.W)))

    val out = Decoupled(Vec(outChannels, Vec(outputHeight, Vec(outputWidth, SInt(accumulatorBitWidth.W)))))
  })

  // State
  val idle :: clearMac :: accumulate :: storeOutput :: waitOutput :: Nil = Enum(5)
  val state = RegInit(idle)

  // Counter Index
  val outputIndex = RegInit(0.U(counterWidth(totalOutputs).W))

  val inChannel = RegInit(0.U(counterWidth(inChannels).W))
  val kernelY = RegInit(0.U(counterWidth(kernelSize).W))
  val kernelX = RegInit(0.U(counterWidth(kernelSize).W))

  // Output storage
  val outputs = RegInit(0.U.asTypeOf(io.out.bits))

  io.out.bits := outputs

  // Control
  io.in.ready := state === idle
  io.out.valid := state === waitOutput

  // Input Storage
  val inputReg = RegInit(0.U.asTypeOf(io.in.bits))

  when(io.in.fire) {
    inputReg := io.in.bits
  }

  // Shared MAC
  val macs = Seq.fill(macCount){ Module(new MAC(activationBitWidth, accumulatorBitWidth)) }

  for (lane <- 0 until macCount) {

    // Each MAC works on a different flattened output element
    val flatIndex = outputIndex +& lane.U
    val validLane = flatIndex < totalOutputs.U

    // Avoid invalid dynamic Vec accesses on the last partial batch
    val safeFlatIndex = Mux(validLane, flatIndex, 0.U)

    // Convert flattened index -> [output channel][row][column]
    val outChannel = safeFlatIndex / outputPlaneSize.U
    val remainder = safeFlatIndex % outputPlaneSize.U
    val outY = remainder / outputWidth.U
    val outX = remainder % outputWidth.U

    // MAC control
    val mac = macs(lane)

    mac.io.clear := state === clearMac
    mac.io.enable := state === accumulate && validLane
    mac.io.x_input := 0.S
    mac.io.y_input := 0.S

    // Weight
    when(validLane) {
      mac.io.y_input := io.weights(outChannel)(inChannel)(kernelY)(kernelX)
    }

    // Input coordinate
    val paddedY = (outY * stride.U) +& kernelY
    val paddedX = (outX * stride.U) +& kernelX

    val inside = validLane && paddedY >= padding.U && paddedY < (height + padding).U && paddedX >= padding.U && paddedX < (width + padding).U

    val inputY = paddedY - padding.U
    val inputX = paddedX - padding.U

    val safeY = Mux(inside, inputY, 0.U)
    val safeX = Mux(inside, inputX, 0.U)

    when(inside) {
      mac.io.x_input := inputReg(inChannel)(safeY)(safeX)
    }
  }

  // --------------------------------------------------------------------------
  // Controller
  // --------------------------------------------------------------------------

  switch(state) {
    // Idle
    is(idle) {
      when(io.in.fire) {
        outputIndex := 0.U
        inChannel := 0.U
        kernelY := 0.U
        kernelX := 0.U
        state := clearMac
      }
    }

    // Clear accumulator before a new output element
    is(clearMac) {
      inChannel := 0.U
      kernelY := 0.U
      kernelX := 0.U

      state := accumulate
    }

    // Accumulate
    is(accumulate) {
      when(kernelX === (kernelSize - 1).U) {
        kernelX := 0.U
        when(kernelY === (kernelSize - 1).U) {
          kernelY := 0.U
          when(inChannel === (inChannels - 1).U) {
            inChannel := 0.U
            state := storeOutput
          }.otherwise {
            inChannel := inChannel + 1.U
          }
        }.otherwise {
          kernelY := kernelY + 1.U
        }
      }.otherwise {
        kernelX := kernelX + 1.U
      }
    }

    // Store finished output element
    is(storeOutput) {

      // Store one result from each valid MAC lane
      for (lane <- 0 until macCount) {
        val flatIndex = outputIndex +& lane.U
        val validLane = flatIndex < totalOutputs.U
        val safeFlatIndex = Mux(validLane, flatIndex, 0.U)
        val outChannel = safeFlatIndex / outputPlaneSize.U
        val remainder = safeFlatIndex % outputPlaneSize.U

        val outY = remainder / outputWidth.U
        val outX = remainder % outputWidth.U

        when(validLane) {
          outputs(outChannel)(outY)(outX) := macs(lane).io.result + io.bias(outChannel).pad(accumulatorBitWidth)
        }
      }

      // Move to the next group of outputs
      val nextOutputIndex = outputIndex +& macCount.U

      when(nextOutputIndex >= totalOutputs.U) {
        state := waitOutput
      }.otherwise {
        outputIndex := nextOutputIndex
        state := clearMac
      }
    }

    // Wait for consumer to be ready
    is(waitOutput) {
      when(io.out.fire) {
        state := idle
      }
    }
  }
}