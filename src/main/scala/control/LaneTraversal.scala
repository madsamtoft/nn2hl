package control

import chisel3._
import chisel3.util._
import TraversalMath.{addConstant, counterWidth}

/** Complete outputs l, l+P, ... belong to one scalar chain. No arithmetic is
  * parallelized inside an operator. Counters advance when dispatch reserves a
  * request, independently of its eventual RAM issue and operand acceptance.
  */
class LaneTraversal(pattern: AccessPattern, outputs: Int, lane: Int, parallelism: Int,
                    capacity: Int, width: Int, storage: StorageLayout) extends Module {
  require(parallelism > 0 && isPow2(parallelism) && lane >= 0 && lane < parallelism)
  val io = IO(new TraversalIO(1, capacity, width))
  val busy = RegInit(false.B)
  val output = RegInit(lane.U(counterWidth(outputs + parallelism).W))
  val finalOutput = output +& parallelism.U >= outputs.U
  io.request := 0.U.asTypeOf(io.request)
  io.request.laneValid(0) := busy
  when(io.start) { busy := (lane < outputs).B; output := lane.U }

  pattern match {
    case p: Window =>
      require(outputs == p.outputs)
      val windows = Module(new ConvLaneTraversal(p, lane, parallelism, capacity, width, storage))
      windows.io.start := io.start
      windows.io.advance := io.advance
      io.request := windows.io.request
    case p: Sequential if p.broadcastOutputs.nonEmpty =>
      require(p.axis.isEmpty && p.passes == 1 && !p.finalFlatPass)
      require(p.broadcastOutputs.contains(outputs))
      val feature = RegInit(0.U(counterWidth(p.elements).W))
      val end = feature === (p.elements - 1).U
      io.request.address(0) := LaneTraversal.physical(feature, p.elements, storage, capacity)
      io.request.enable(0) := busy
      io.request.first := busy && feature === 0.U
      io.request.endGroup := busy && end
      io.request.last := busy && end && finalOutput
      when(busy && io.advance) {
        feature := Mux(end, 0.U, feature + 1.U)
        when(end) {
          output := output + parallelism.U
          when(finalOutput) { busy := false.B }
        }
      }
      when(io.start) { feature := 0.U }
    case p: Sequential =>
      require(p.axis.isEmpty && p.passes == 1 && p.broadcastOutputs.isEmpty)
      io.request.address(0) := LaneTraversal.physical(output, p.elements, storage, capacity)
      io.request.enable(0) := busy
      io.request.first := busy
      io.request.endGroup := busy
      io.request.last := busy && finalOutput
      when(busy && io.advance) {
        output := output + parallelism.U
        when(finalOutput) { busy := false.B }
      }
    case p: PoolWindow =>
      val stride = storage.channelStride(p.shape).getOrElse(p.shape.tail.product)
      val first = lane min (outputs - 1) // empty lanes never issue a request
      val initialX = first % p.outputWidth
      val initialY = first / p.outputWidth % p.outputHeight
      val initialChannel = first / (p.outputWidth * p.outputHeight)
      val initialAddress = BigInt(initialChannel) * stride +
        (BigInt(initialY) * p.strides(0) - p.pads(0)) * p.shape(2) + BigInt(initialX) * p.strides(1) - p.pads(1)
      val aw = counterWidth(capacity)
      val x = RegInit(initialX.U(counterWidth(p.outputWidth).W))
      val y = RegInit(initialY.U(counterWidth(p.outputHeight).W))
      val ky = RegInit(0.U(counterWidth(p.kernel(0)).W))
      val kx = RegInit(0.U(counterWidth(p.kernel(1)).W))
      val address = RegInit((initialAddress & ((BigInt(1) << aw) - 1)).U(aw.W))
      val insideX = (x * p.strides(1).U).zext +& kx.zext -& p.pads(1).S
      val insideY = (y * p.strides(0).U).zext +& ky.zext -& p.pads(0).S
      val inside = insideX >= 0.S && insideX < p.shape(2).S && insideY >= 0.S && insideY < p.shape(1).S
      val end = ky === (p.kernel(0) - 1).U && kx === (p.kernel(1) - 1).U
      // P is constant. Advance coordinates by P with at most one carry per
      // dimension, rather than divide/remainder of a live output identity.
      val dx = parallelism % p.outputWidth
      val dy = parallelism / p.outputWidth % p.outputHeight
      val dc = parallelism / (p.outputWidth * p.outputHeight)
      val sx = x +& dx.U
      val carryX = sx >= p.outputWidth.U
      val sy = (y +& dy.U) +& carryX.asUInt
      val carryY = sy >= p.outputHeight.U
      val delta = BigInt(dx) * p.strides(1) + BigInt(dy) * p.strides(0) * p.shape(2) + BigInt(dc) * stride
      val wrapX = BigInt(p.strides(0)) * p.shape(2) - BigInt(p.outputWidth) * p.strides(1)
      val wrapY = BigInt(stride) - BigInt(p.outputHeight) * p.strides(0) * p.shape(2)
      val lastTap = BigInt(p.kernel(0) - 1) * p.shape(2) + p.kernel(1) - 1
      val nextAddress = Mux(carryY,
        Mux(carryX, addConstant(address, delta + wrapX + wrapY - lastTap), addConstant(address, delta + wrapY - lastTap)),
        Mux(carryX, addConstant(address, delta + wrapX - lastTap), addConstant(address, delta - lastTap)))
      io.request.address(0) := Mux(inside, address, 0.U)
      io.request.enable(0) := busy && inside
      io.request.first := busy && ky === 0.U && kx === 0.U
      io.request.endGroup := busy && end
      io.request.last := busy && end && finalOutput
      io.request.paddingValue := (-(BigInt(1) << (p.bitWidth - 1))).S(width.W)
      when(busy && io.advance) {
        when(kx =/= (p.kernel(1) - 1).U) {
          kx := kx + 1.U; address := addConstant(address, 1)
        }.elsewhen(ky =/= (p.kernel(0) - 1).U) {
          kx := 0.U; ky := ky + 1.U
          address := addConstant(address, BigInt(p.shape(2)) - p.kernel(1) + 1)
        }.otherwise {
          kx := 0.U; ky := 0.U
          output := output + parallelism.U
          x := Mux(carryX, sx - p.outputWidth.U, sx)
          y := Mux(carryY, sy - p.outputHeight.U, sy)
          address := nextAddress
          when(finalOutput) { busy := false.B }
        }
      }
      when(io.start) {
        x := initialX.U; y := initialY.U; kx := 0.U; ky := 0.U
        address := (initialAddress & ((BigInt(1) << aw) - 1)).U
      }
    case _ => throw new IllegalArgumentException("Lane traversal supports sequential, Linear, Conv and MaxPool work only")
  }
}

object LaneTraversal {
  /** Static block geometry, including shape aliases; no runtime division. */
  def physical(index: UInt, elements: Int, storage: StorageLayout, capacity: Int): UInt = storage match {
    case StorageLayout.Packed => index
    case StorageLayout.ChannelSpaced(block, stride) =>
      require(elements % block == 0)
      require(BigInt(elements / block - 1) * stride + block <= capacity)
      val gap = MuxCase(0.U, (1 until elements / block).reverse.map { b =>
        (index >= (b * block).U) -> (b * (stride - block)).U
      })
      index +& gap
  }
}
