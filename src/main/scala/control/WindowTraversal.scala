package control

import chisel3._
import stream.TensorStream.counterWidth
import control.TraversalMath.{addConstant, beats}

/** Incremental per-lane window state. No runtime division, modulo or multiplication.
  * P output positions can cross several rows/planes; constant quotient/remainder
  * steps and two rollover comparisons handle this without P chained increments.
  */
class WindowTraversal(p: Window, parallelism: Int, capacity: Int, dataWidth: Int) extends Module {
  require(parallelism > 0 && capacity >= p.elements && dataWidth > 0)
  require(p.paddingValue >= -(BigInt(1) << (dataWidth - 1)) && p.paddingValue < (BigInt(1) << (dataWidth - 1)))
  val io = IO(new TraversalIO(parallelism, capacity, dataWidth))
  private val addressWidth = counterWidth(capacity)
  private val inputHeight = p.shape(1)
  private val inputWidth = p.shape(2)
  private val outputBeats = beats(p.outputs, parallelism)
  private val reductionChannels = if (p.reduceChannels) p.shape.head else 1
  private val planeStride = BigInt(inputHeight) * inputWidth
  private val dx = parallelism % p.outputWidth
  private val dy = (parallelism / p.outputWidth) % p.outputHeight
  private val dc = parallelism / (p.outputWidth * p.outputHeight)
  private val kernelRowCorrection = BigInt(p.dilations(0)) * inputWidth - BigInt(p.kernel(1) - 1) * p.dilations(1)
  private val channelCorrection = planeStride - BigInt(p.kernel(0) - 1) * p.dilations(0) * inputWidth - BigInt(p.kernel(1) - 1) * p.dilations(1)

  private val kernelXReg = RegInit(0.U(counterWidth(p.kernel(1)).W))
  private val kernelYReg = RegInit(0.U(counterWidth(p.kernel(0)).W))
  private val channelReg = RegInit(0.U(counterWidth(reductionChannels).W))
  private val outputBeatReg = RegInit(0.U(counterWidth(outputBeats).W))
  private val kernelXLast = kernelXReg === (p.kernel(1) - 1).U
  private val kernelYLast = kernelYReg === (p.kernel(0) - 1).U
  private val channelLast = channelReg === (reductionChannels - 1).U
  private val end = kernelXLast && kernelYLast && channelLast
  private val finalOutput = outputBeatReg === (outputBeats - 1).U
  private val restart = io.start || (io.advance && end && finalOutput)
  io.request := 0.U.asTypeOf(io.request)
  io.request.first := kernelXReg === 0.U && kernelYReg === 0.U && channelReg === 0.U
  io.request.endGroup := end
  io.request.last := end && finalOutput
  io.request.paddingValue := p.paddingValue.S(dataWidth.W)

  when(io.advance) {
    when(!kernelXLast) { kernelXReg := addConstant(kernelXReg, 1) }
      .otherwise {
        kernelXReg := 0.U
        when(!kernelYLast) { kernelYReg := addConstant(kernelYReg, 1) }
          .otherwise {
            kernelYReg := 0.U
            when(!channelLast) { channelReg := addConstant(channelReg, 1) }
              .otherwise { channelReg := 0.U; outputBeatReg := addConstant(outputBeatReg, 1) }
          }
      }
  }
  when(restart) { kernelXReg := 0.U; kernelYReg := 0.U; channelReg := 0.U; outputBeatReg := 0.U }

  for (lane <- 0 until parallelism) {
    // All initial divisions/moduli/multiplications are on Scala constants.
    val initialOutput = if (lane < p.outputs) lane else 0
    val initialX = initialOutput % p.outputWidth
    val initialY = (initialOutput / p.outputWidth) % p.outputHeight
    val initialChannel = if (p.reduceChannels) 0 else initialOutput / (p.outputWidth * p.outputHeight)
    val initialBaseX = initialX * p.strides(1)
    val initialBaseY = initialY * p.strides(0)
    val initialAddress = BigInt(initialChannel) * planeStride + BigInt(initialBaseY - p.pads(0)) * inputWidth + initialBaseX - p.pads(1)
    val addressModulus = BigInt(1) << addressWidth
    val initialAddressBits = ((initialAddress % addressModulus) + addressModulus) % addressModulus
    val outputXReg = RegInit(initialX.U(counterWidth(p.outputWidth).W))
    val outputYReg = RegInit(initialY.U(counterWidth(p.outputHeight).W))
    val baseAddressReg = RegInit(initialAddressBits.U(addressWidth.W))
    val addressReg = RegInit(initialAddressBits.U(addressWidth.W))
    val laneValidReg = RegInit((lane < p.outputs).B)

    // Decide carries using current coordinates, without adding P on the decision path.
    val wrapX = if (dx == 0) false.B else outputXReg >= (p.outputWidth - dx).U
    def wrapsY(extraRow: Int): Bool = {
      val step = dy + extraRow
      if (step == 0) false.B else if (step == p.outputHeight) true.B else outputYReg >= (p.outputHeight - step).U
    }
    val wrapY = Mux(wrapX, wrapsY(1), wrapsY(0))
    def xStep(xWrap: Boolean): BigInt = BigInt(dx - (if (xWrap) p.outputWidth else 0))
    def yStep(xWrap: Boolean, yWrap: Boolean): BigInt = BigInt(dy + (if (xWrap) 1 else 0) - (if (yWrap) p.outputHeight else 0))
    def addressStep(xWrap: Boolean, yWrap: Boolean): BigInt = {
      val channelStep = if (p.reduceChannels) BigInt(0) else BigInt(dc + (if (yWrap) 1 else 0)) * planeStride
      xStep(xWrap) * p.strides(1) + yStep(xWrap, yWrap) * p.strides(0) * inputWidth + channelStep
    }
    // Each branch is one constant addition from an existing register, not a sum chain.
    def nextValue(value: UInt, step: (Boolean, Boolean) => BigInt): UInt = {
      Mux(wrapX, Mux(wrapY, addConstant(value, step(true, true)), addConstant(value, step(true, false))), Mux(wrapY, addConstant(value, step(false, true)), addConstant(value, step(false, false))))
    }
    val nextBaseAddress = nextValue(baseAddressReg, addressStep)

    // Valid, unpadded windows cannot leave the tensor. Select this at elaboration:
    // no padded-coordinate registers, coordinate updates or bounds comparators.
    val inside = if (p.pads.forall(_ == 0)) laneValidReg else {
      val baseXReg = RegInit(initialBaseX.U(counterWidth((p.outputWidth - 1) * p.strides(1) + 1).W))
      val baseYReg = RegInit(initialBaseY.U(counterWidth((p.outputHeight - 1) * p.strides(0) + 1).W))
      val xReg = RegInit(initialBaseX.U(counterWidth((p.outputWidth - 1) * p.strides(1) + (p.kernel(1) - 1) * p.dilations(1) + 1).W))
      val yReg = RegInit(initialBaseY.U(counterWidth((p.outputHeight - 1) * p.strides(0) + (p.kernel(0) - 1) * p.dilations(0) + 1).W))
      val nextBaseX = Mux(wrapX, addConstant(baseXReg, xStep(true) * p.strides(1)), addConstant(baseXReg, xStep(false) * p.strides(1)))
      val nextBaseY = nextValue(baseYReg, (x: Boolean, y: Boolean) => yStep(x, y) * p.strides(0))
      when(io.advance) {
        when(!kernelXLast) { xReg := addConstant(xReg, p.dilations(1)) }
          .elsewhen(!kernelYLast) { xReg := baseXReg; yReg := addConstant(yReg, p.dilations(0)) }
          .elsewhen(!channelLast) { xReg := baseXReg; yReg := baseYReg }
          .otherwise { baseXReg := nextBaseX; baseYReg := nextBaseY; xReg := nextBaseX; yReg := nextBaseY }
      }
      when(restart) { baseXReg := initialBaseX.U; baseYReg := initialBaseY.U; xReg := initialBaseX.U; yReg := initialBaseY.U }
      // Wrapped padding addresses are never enabled.
      laneValidReg && xReg >= p.pads(1).U && xReg < (inputWidth + p.pads(1)).U && yReg >= p.pads(0).U && yReg < (inputHeight + p.pads(0)).U
    }
    io.request.address(lane) := Mux(inside, addressReg, 0.U)
    io.request.enable(lane) := inside
    io.request.laneValid(lane) := laneValidReg

    when(io.advance) {
      when(!kernelXLast) {
        addressReg := addConstant(addressReg, p.dilations(1))
      }.elsewhen(!kernelYLast) {
        addressReg := addConstant(addressReg, kernelRowCorrection)
      }.elsewhen(!channelLast) {
        addressReg := addConstant(addressReg, channelCorrection)
      }.otherwise {
        outputXReg := Mux(wrapX, addConstant(outputXReg, xStep(true)), addConstant(outputXReg, xStep(false)))
        outputYReg := nextValue(outputYReg, yStep)
        baseAddressReg := nextBaseAddress
        addressReg := nextBaseAddress
        val finalLane = lane < p.outputs - (outputBeats - 1) * parallelism
        laneValidReg := (if (outputBeats == 1) (lane < p.outputs).B else outputBeatReg =/= (outputBeats - 2).U || finalLane.B)
      }
    }
    when(restart) {
      outputXReg := initialX.U
      outputYReg := initialY.U
      baseAddressReg := initialAddressBits.U
      addressReg := initialAddressBits.U
      laneValidReg := (lane < p.outputs).B
    }
  }
}
