package control

import chisel3._
import chisel3.util._
import TraversalMath.{addConstant, counterWidth}

/** Complete windows lane, lane+P, ...; channel/kernel tap order is unchanged.
  * Address/coordinate state advances on reservation, before RAM or core stalls.
  * Output-channel identity deliberately has no role in input-window addressing.
  */
class ConvLaneTraversal(p: Window, lane: Int, parallelism: Int, capacity: Int,
                        width: Int, storage: StorageLayout) extends Module {
  require(parallelism > 0 && isPow2(parallelism) && lane >= 0 && lane < parallelism)
  val io = IO(new TraversalIO(1, capacity, width))
  val channelStride = storage.channelStride(Seq(p.inChannels, p.height, p.width))
    .getOrElse(p.height * p.width)
  val first = lane min (p.outputs - 1)
  val initialX = first % p.outputWidth
  val initialY = first / p.outputWidth % p.outputHeight
  val initialAddress = (BigInt(initialY) * p.strideY - p.padY) * p.width +
    BigInt(initialX) * p.strideX - p.padX
  val aw = counterWidth(capacity)
  val initialBits = initialAddress & ((BigInt(1) << aw) - 1)
  val busy = RegInit(false.B)
  val output = RegInit(lane.U(counterWidth(p.outputs + parallelism).W))
  val x = RegInit(initialX.U(counterWidth(p.outputWidth).W))
  val y = RegInit(initialY.U(counterWidth(p.outputHeight).W))
  val ic = RegInit(0.U(counterWidth(p.inChannels).W))
  val ky = RegInit(0.U(counterWidth(p.kernelHeight).W))
  val kx = RegInit(0.U(counterWidth(p.kernelWidth).W))
  val address = RegInit(initialBits.U(aw.W))
  val insideX = (x * p.strideX.U).zext +& kx.zext -& p.padX.S
  val insideY = (y * p.strideY.U).zext +& ky.zext -& p.padY.S
  val inside = insideX >= 0.S && insideX < p.width.S && insideY >= 0.S && insideY < p.height.S
  val endRow = kx === (p.kernelWidth - 1).U
  val endPlane = endRow && ky === (p.kernelHeight - 1).U
  val end = endPlane && ic === (p.inChannels - 1).U
  val finalOutput = output +& parallelism.U >= p.outputs.U
  val dx = parallelism % p.outputWidth
  val dy = parallelism / p.outputWidth % p.outputHeight
  val sx = x +& dx.U
  val carryX = sx >= p.outputWidth.U
  val sy = (y +& dy.U) +& carryX.asUInt
  val carryY = sy >= p.outputHeight.U
  val delta = BigInt(dx) * p.strideX + BigInt(dy) * p.strideY * p.width
  val wrapX = BigInt(p.strideY) * p.width - BigInt(p.outputWidth) * p.strideX
  val wrapY = -BigInt(p.outputHeight) * p.strideY * p.width
  val lastKernel = BigInt(p.kernelHeight - 1) * p.width + p.kernelWidth - 1
  val lastTap = BigInt(p.inChannels - 1) * channelStride + lastKernel
  val nextAddress = Mux(carryY,
    Mux(carryX, addConstant(address, delta + wrapX + wrapY - lastTap), addConstant(address, delta + wrapY - lastTap)),
    Mux(carryX, addConstant(address, delta + wrapX - lastTap), addConstant(address, delta - lastTap)))
  io.request := 0.U.asTypeOf(io.request)
  io.request.address(0) := Mux(inside, address, 0.U)
  io.request.laneValid(0) := busy
  io.request.enable(0) := busy && inside
  io.request.first := busy && ic === 0.U && ky === 0.U && kx === 0.U
  io.request.endGroup := busy && end
  io.request.last := busy && end && finalOutput
  // Conv padding is a real zero operand, with no physical activation read.
  io.request.paddingValue := 0.S
  when(busy && io.advance) {
    when(!endRow) {
      kx := kx + 1.U; address := addConstant(address, 1)
    }.elsewhen(!endPlane) {
      kx := 0.U; ky := ky + 1.U
      address := addConstant(address, BigInt(p.width) - p.kernelWidth + 1)
    }.elsewhen(!end) {
      kx := 0.U; ky := 0.U; ic := ic + 1.U
      address := addConstant(address, BigInt(channelStride) - lastKernel)
    }.otherwise {
      kx := 0.U; ky := 0.U; ic := 0.U
      output := output + parallelism.U
      x := Mux(carryX, sx - p.outputWidth.U, sx)
      y := Mux(carryY, sy - p.outputHeight.U, sy)
      address := nextAddress
      when(finalOutput) { busy := false.B }
    }
  }
  when(io.start) {
    busy := (lane < p.outputs).B; output := lane.U
    x := initialX.U; y := initialY.U; kx := 0.U; ky := 0.U; ic := 0.U
    address := initialBits.U
  }
}
