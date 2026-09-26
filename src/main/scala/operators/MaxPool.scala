package operators

import chisel3._
import chisel3.util._

import memory.TensorReadPort
import operators.common.QuantizedMath
import stream.TensorBeat
import stream.TensorStream.{counterWidth, finalBeat}

class MaxPool(inputShape: Seq[Int], kernelShape: Seq[Int], strides: Seq[Int], pads: Seq[Int], parallelism: Int,
              bitWidth: Int) extends Module {
  require(inputShape.length == 3, s"MaxPool expects [C, H, W], got $inputShape")
  require(kernelShape.length == 2, s"MaxPool expects kernel shape [KH, KW], got $kernelShape")
  require(strides.length == 2, s"MaxPool expects strides [SH, SW], got $strides")
  require(pads.length == 4, s"MaxPool expects pads [top, left, bottom, right], got $pads")
  require(inputShape.forall(_ > 0))
  require(kernelShape.forall(_ > 0))
  require(strides.forall(_ > 0))
  require(pads.forall(_ >= 0))
  require(parallelism > 0)
  require(bitWidth > 0)

  private val channels = inputShape(0)
  private val inputHeight = inputShape(1)
  private val inputWidth = inputShape(2)

  private val kernelHeight = kernelShape(0)
  private val kernelWidth = kernelShape(1)

  private val strideHeight = strides(0)
  private val strideWidth = strides(1)

  private val padTop = pads(0)
  private val padLeft = pads(1)
  private val padBottom = pads(2)
  private val padRight = pads(3)

  private val outputHeight = (inputHeight + padTop + padBottom - kernelHeight) / strideHeight + 1
  private val outputWidth = (inputWidth + padLeft + padRight - kernelWidth) / strideWidth + 1

  private val numInputElements = inputShape.product
  private val numOutputElements = channels * outputHeight * outputWidth
  private val kernelElements = kernelHeight * kernelWidth

  private val inputMinimum = QuantizedMath.signedMinimum(bitWidth)

  val io = IO(new Bundle {
    val in = new TensorReadPort(parallelism, numInputElements, bitWidth)
    val out = Decoupled(new TensorBeat(parallelism, bitWidth))
  })

  private val read :: process :: emit :: Nil = Enum(3)
  val state = RegInit(read)

  val outputIndex = RegInit(0.U(counterWidth(numOutputElements).W))
  val kernelIndex = RegInit(0.U(counterWidth(kernelElements).W))
  val maxima = RegInit(VecInit(Seq.fill(parallelism)(inputMinimum.S(bitWidth.W))))
  val finalKernelElement = kernelIndex === (kernelElements - 1).U
  val finalOutputBeat = finalBeat(outputIndex, parallelism, numOutputElements)

  //  Each lane computes one output element.
  //  The same kernel offset is applied to every active lane during a read.
  val kernelRow = kernelIndex / kernelWidth.U
  val kernelCol = kernelIndex % kernelWidth.U
  val laneValid = Wire(Vec(parallelism, Bool()))
  val memoryValid = Wire(Vec(parallelism, Bool()))

  for (lane <- 0 until parallelism) {
    val flatOutputIndex = outputIndex +& lane.U
    laneValid(lane) := flatOutputIndex < numOutputElements.U
    val outputPlaneSize = outputHeight * outputWidth
    val channel = flatOutputIndex / outputPlaneSize.U
    val spatialIndex = flatOutputIndex % outputPlaneSize.U
    val outputRow = spatialIndex / outputWidth.U
    val outputCol = spatialIndex % outputWidth.U

    // Coordinates are kept in the padded coordinate system first.
    // This avoids signed arithmetic for negative padding positions.
    val paddedRow = outputRow * strideHeight.U + kernelRow
    val paddedCol = outputCol * strideWidth.U + kernelCol
    val rowValid = (paddedRow >= padTop.U) && (paddedRow < (inputHeight + padTop).U)
    val colValid = (paddedCol >= padLeft.U) && (paddedCol < (inputWidth + padLeft).U)
    memoryValid(lane) := laneValid(lane) && rowValid && colValid
    val inputRow = paddedRow - padTop.U
    val inputCol = paddedCol - padLeft.U
    val inputAddress = channel * (inputHeight * inputWidth).U + inputRow * inputWidth.U + inputCol
    io.in.address(lane) := Mux(memoryValid(lane), inputAddress, 0.U)
    io.in.enable(lane) := memoryValid(lane)
  }

  // TensorMemory is only requested while reading a kernel position.
  io.in.request := state === read
  val readFire = io.in.request && io.in.ready

  // The buffered input tensor may be released after the final output beat has been accepted.
  io.in.release := (state === emit) && io.out.fire && finalOutputBeat

  // Output is held stable while downstream applies backpressure.
  io.out.valid := state === emit
  io.out.bits.data := maxima
  io.out.bits.laneValid := laneValid
  io.out.bits.last := finalOutputBeat

  switch(state) {
    is(read) {
      when(readFire) {
        state := process
      }
    }

    is(process) {
      for (lane <- 0 until parallelism) {
        val value = Mux(memoryValid(lane), io.in.data(lane), inputMinimum.S(bitWidth.W))
        maxima(lane) := Mux(value > maxima(lane), value, maxima(lane))
      }
      when(finalKernelElement) {
        kernelIndex := 0.U
        state := emit
      }.otherwise {
        kernelIndex := kernelIndex + 1.U
        state := read
      }
    }

    is(emit) {
      when(io.out.fire) {
        for (lane <- 0 until parallelism) {
          maxima(lane) := inputMinimum.S(bitWidth.W)
        }
        when(finalOutputBeat) {
          outputIndex := 0.U
        }.otherwise {
          outputIndex := outputIndex + parallelism.U
        }
        state := read
      }
    }
  }
}