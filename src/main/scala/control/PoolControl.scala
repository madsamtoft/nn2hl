package control

import chisel3._
import chisel3.util.log2Ceil
import control.TraversalMath.addConstant

/** One stage-configured, scalar pooling traversal. */
class PoolControl(p: PoolWindow, capacity: Int, dataWidth: Int, inputChannelStride: Option[Int] = None) extends Module {
  require(capacity >= p.elements && dataWidth > 0)
  inputChannelStride.foreach { stride => require(stride >= p.shape.tail.product, "Physical channel stride cannot overlap a plane") }
  private def counterWidth(elements: Int): Int = math.max(1, log2Ceil(elements))
  private val channelStride = inputChannelStride.getOrElse(p.shape.tail.product)
  private val addressWidth = counterWidth(capacity)
  // Precompute corrections from the final tap back to the next window/row/channel.
  // BigInt keeps large geometries and negative padding offsets in host arithmetic.
  private val rowStride = BigInt(p.shape(2))
  private val lastTap = BigInt(p.kernel(0) - 1) * rowStride + p.kernel(1) - 1
  private val lastColumn = BigInt(p.outputWidth - 1) * p.strides(1)
  private val lastRow = BigInt(p.outputHeight - 1) * p.strides(0) * rowStride
  private val initialAddress = (-BigInt(p.pads(0)) * rowStride - p.pads(1)) &
    ((BigInt(1) << addressWidth) - 1)
  val io = IO(new TraversalIO(1, capacity, dataWidth))

  private val busy = RegInit(false.B)
  private val channel = RegInit(0.U(counterWidth(p.channels).W))
  private val outputY = RegInit(0.U(counterWidth(p.outputHeight).W))
  private val outputX = RegInit(0.U(counterWidth(p.outputWidth).W))
  private val kernelY = RegInit(0.U(counterWidth(p.kernel(0)).W))
  private val kernelX = RegInit(0.U(counterWidth(p.kernel(1)).W))
  // Wrap only at the physical address width, just as the original request did.
  // Padded taps remain disabled; valid coordinates recover the physical address.
  private val address = RegInit(initialAddress.U(addressWidth.W))

  private val x = ((outputX * p.strides(1).U).zext +& kernelX.zext) -& BigInt(p.pads(1)).S
  private val y = ((outputY * p.strides(0).U).zext +& kernelY.zext) -& BigInt(p.pads(0)).S
  private val inside = x >= 0.S && x < BigInt(p.shape(2)).S && y >= 0.S && y < BigInt(p.shape(1)).S
  private val end = kernelY === (p.kernel(0) - 1).U && kernelX === (p.kernel(1) - 1).U

  io.request.address(0) := Mux(busy && inside, address.asUInt, 0.U)
  io.request.enable(0) := busy && inside
  io.request.laneValid(0) := busy
  io.request.first := busy && kernelY === 0.U && kernelX === 0.U
  io.request.endGroup := busy && end
  io.request.last := (busy && end && channel === (p.channels - 1).U) &&
                     (outputY === (p.outputHeight - 1).U) &&
                     (outputX === (p.outputWidth  - 1).U)
  io.request.paddingValue := (-(BigInt(1) << (p.bitWidth - 1))).S(dataWidth.W)

  when(io.start) {
    busy := true.B
    channel := 0.U
    outputY := 0.U
    outputX := 0.U
    kernelY := 0.U
    kernelX := 0.U
    address := initialAddress.U
  }.elsewhen(busy && io.advance) {
    when(kernelX =/= (p.kernel(1) - 1).U) {
      kernelX := kernelX + 1.U
      address := addConstant(address, 1)
    }.otherwise {
      kernelX := 0.U
      when(kernelY =/= (p.kernel(0) - 1).U) {
        kernelY := kernelY + 1.U
        address := addConstant(address, rowStride - (p.kernel(1) - 1))
      }.otherwise {
        kernelY := 0.U
        when(outputX =/= (p.outputWidth - 1).U) {
          outputX := outputX + 1.U
          address := addConstant(address, BigInt(p.strides(1)) - lastTap)
        }.otherwise {
          outputX := 0.U
          when(outputY =/= (p.outputHeight - 1).U) {
            outputY := outputY + 1.U
            address := addConstant(address, BigInt(p.strides(0)) * rowStride - lastColumn - lastTap)
          }.otherwise {
            outputY := 0.U
            when(channel =/= (p.channels - 1).U) {
              channel := channel + 1.U
              address := addConstant(address, BigInt(channelStride) - lastRow - lastColumn - lastTap)
            }.otherwise {
              channel := 0.U; busy := false.B
              address := initialAddress.U
            }
          }
        }
      }
    }
  }
}
