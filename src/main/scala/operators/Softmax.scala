package operators

import chisel3._
import chisel3.util._

import memory.TensorReadPort
import stream.TensorStream._
import operators.common.QuantizedMath
import stream.TensorBeat

class Softmax(inputShape: Seq[Int], axis: Int, parallelism: Int, inputWidth: Int, outputWidth: Int, inputScale: Double,
              outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
  require(inputShape.nonEmpty)
  require(axis >= 0 && axis < inputShape.length)
  require(parallelism > 0)
  require(inputWidth > 0 && inputWidth <= 16)
  require(outputWidth > 0)
  require(inputScale > 0.0 && java.lang.Double.isFinite(inputScale))
  require(outputScale > 0.0 && java.lang.Double.isFinite(outputScale))
  require(fractionalBits > 0 && fractionalBits <= 52)

  private val numElements = inputShape.product
  private val axisSize = inputShape(axis)
  private val innerSize = inputShape.drop(axis + 1).product
  private val outerSize = inputShape.take(axis).product
  private val numGroups = outerSize * innerSize

  private val inputMinimum = QuantizedMath.signedMinimum(inputWidth)
  private val outputMinimum = QuantizedMath.signedMinimum(outputWidth)
  private val outputMaximum = QuantizedMath.signedMaximum(outputWidth)

  private val exponentialWidth = fractionalBits + 1
  private val sumWidth = fractionalBits + log2Ceil(axisSize max 2) + 2

  private val fixedOne = BigInt(1) << fractionalBits
  private val probabilityLevels = BigInt(math.round(1.0 / outputScale))
  private val tableSize = 1 << inputWidth

  require(BigInt(outputZeroPoint) >= outputMinimum)
  require(BigInt(outputZeroPoint) <= outputMaximum)
  require(probabilityLevels > 0)

  val io = IO(new Bundle {
    val in = new TensorReadPort(parallelism, numElements, inputWidth)
    val out = Decoupled(new TensorBeat(parallelism, outputWidth))
  })

  /*
   * exp(-difference * inputScale)
   *
   * Stored using fractionalBits fractional bits.
   */
  private val exponentialTable = VecInit(
    (0 until tableSize).map { difference =>
      val exponential = math.exp(-difference.toDouble * inputScale)
      BigInt(math.round(exponential * fixedOne.toDouble)).U(exponentialWidth.W)
    }
  )

  /*
   * SoftMax requires three passes:
   *
   *   maxRead -> maxProcess
   *   expRead -> expProcess
   *   emitRead -> emitCompute -> emitOutput
   *
   * emitCompute stores the result before emitOutput so downstream
   * backpressure does not depend on TensorMemory holding its read data.
   */
  private val maxRead :: maxProcess :: expRead :: expProcess :: emitRead :: emitCompute :: emitOutput :: Nil = Enum(7)

  val state = RegInit(maxRead)
  val outputIndex = RegInit(0.U(counterWidth(numElements).W))
  val maxima = Reg(Vec(numGroups, SInt(inputWidth.W)))
  val normalizationSums = Reg(Vec(numGroups, UInt(sumWidth.W)))
  val currentMaximum = RegInit(inputMinimum.S(inputWidth.W))
  val currentNormalizationSum = RegInit(0.U(sumWidth.W))

  // Output register allows Decoupled backpressure during emitOutput.
  val outputDataReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(outputWidth.W))))
  val outputLaneValidReg = RegInit(VecInit(Seq.fill(parallelism)(false.B)))
  val outputLastReg = RegInit(false.B)

  // Request memory only during one of the read states.
  io.in.request := (state === maxRead) || (state === expRead) || (state === emitRead)

  val readFire = io.in.request && io.in.ready

  // Generate logical tensor addresses.
  val groupIndex = RegInit(0.U(counterWidth(numGroups).W))
  val axisIndex = RegInit(0.U(counterWidth(axisSize).W))

  val outerIndex = groupIndex / innerSize.U
  val innerIndex = groupIndex % innerSize.U

  for (lane <- 0 until parallelism) {
    val currentAxisIndex = axisIndex +& lane.U
    val groupValid = currentAxisIndex < axisSize.U

    val groupAddress =
      ((outerIndex * axisSize.U + currentAxisIndex) * innerSize.U) +
        innerIndex

    val currentOutputIndex = outputIndex +& lane.U
    val outputValid = currentOutputIndex < numElements.U

    when(state === emitRead) {
      io.in.address(lane) := Mux(outputValid, currentOutputIndex, 0.U)
      io.in.enable(lane) := outputValid
    }.otherwise {
      io.in.address(lane) := Mux(groupValid, groupAddress, 0.U)
      io.in.enable(lane) := groupValid
    }
  }

  // Keep TensorMemory until the final output transfer has actually been accepted.
  io.in.release := state === emitOutput && io.out.fire && outputLastReg

  // Maximum
  val finalAxisBeat = finalBeat(axisIndex, parallelism, axisSize)
  val beatMaximum = (0 until parallelism).map { lane =>
      val address = laneAddress(axisIndex, lane, axisSize)
      Mux(address.valid, io.in.data(lane), inputMinimum.S(inputWidth.W))
    }.reduce { (left, right) => Mux(left > right, left, right) }

  // Exponentials + normalization sum
  val groupMaximum = maxima(groupIndex)
  val laneExponentials = Wire(Vec(parallelism, UInt(exponentialWidth.W)))
  for (lane <- 0 until parallelism) {
    val address = laneAddress(axisIndex, lane, axisSize)
    val inputValue = Mux(address.valid, io.in.data(lane), groupMaximum)

    // Expanded subtraction is needed because an INT8 difference can range from 0 to 255.
    val difference = (groupMaximum -& inputValue).asUInt
    val tableIndex = difference(inputWidth - 1, 0)
    laneExponentials(lane) := Mux(address.valid, exponentialTable(tableIndex), 0.U)
  }

  val beatSum = laneExponentials.foldLeft(0.U(sumWidth.W)) { (sum, exponential) =>sum + exponential}

  // Probability calculation
  val finalOutputBeat = finalBeat(outputIndex, parallelism, numElements)

  // Registered output
  io.out.valid := state === emitOutput
  io.out.bits.data := outputDataReg
  io.out.bits.laneValid := outputLaneValidReg
  io.out.bits.last := outputLastReg

  // Controller
  switch(state) {
    // Request the current group of input numElements.
    is(maxRead) {
      when(readFire) {
        state := maxProcess
      }
    }

    // Input data from maxRead is available now.
    is(maxProcess) {
      val nextMaximum = Mux(beatMaximum > currentMaximum, beatMaximum, currentMaximum)
      when(finalAxisBeat) {
        maxima(groupIndex) := nextMaximum
        axisIndex := 0.U
        currentMaximum := inputMinimum.S(inputWidth.W)
        when(groupIndex === (numGroups - 1).U) {
          groupIndex := 0.U
          state := expRead
        }.otherwise {
          groupIndex := groupIndex + 1.U
          state := maxRead
        }
      }.otherwise {
        currentMaximum := nextMaximum
        axisIndex := axisIndex + parallelism.U
        state := maxRead
      }
    }

    // Reread the tensor now that the global maximum is known.
    is(expRead) {
      when(readFire) {
        state := expProcess
      }
    }

    // Calculate exponentials and accumulate the denominator.
    is(expProcess) {
      val nextSum = currentNormalizationSum + beatSum
      when(finalAxisBeat) {
        assert(nextSum =/= 0.U, "SoftMax normalization sum must not be zero")
        normalizationSums(groupIndex) := nextSum
        axisIndex := 0.U
        currentNormalizationSum := 0.U
        when(groupIndex === (numGroups - 1).U) {
          groupIndex := 0.U
          outputIndex := 0.U
          state := emitRead
        }.otherwise {
          groupIndex := groupIndex + 1.U
          state := expRead
        }
      }.otherwise {
        currentNormalizationSum := nextSum
        axisIndex := axisIndex + parallelism.U
        state := expRead
      }
    }

    // Third read of the input tensor.
    is(emitRead) {
      when(readFire) {
        state := emitCompute
      }
    }

    // Calculate probabilities and register them
    is(emitCompute) {
      for (lane <- 0 until parallelism) {
        val address = laneAddress(outputIndex, lane, numElements)
        val flatIndex = outputIndex +& lane.U
        val outer = flatIndex / (axisSize * innerSize).U
        val inner = flatIndex % innerSize.U
        val group = outer * innerSize.U + inner
        val maximum = maxima(group)
        val normalizationSum = normalizationSums(group)
        val safeNormalizationSum = Mux(normalizationSum === 0.U, 1.U, normalizationSum)
        val inputValue = Mux(address.valid, io.in.data(lane), maximum)
        val difference = (maximum -& inputValue).asUInt
        val tableIndex = difference(inputWidth - 1, 0)
        val exponential = Mux(address.valid, exponentialTable(tableIndex), 0.U)
        val numerator = exponential * probabilityLevels.U
        val rounded = QuantizedMath.divideRoundEven(numerator, safeNormalizationSum)
        val shifted = rounded.zext + outputZeroPoint.S
        outputDataReg(lane) := Mux(address.valid, QuantizedMath.clampSigned(shifted, outputWidth), 0.S)
        outputLaneValidReg(lane) := address.valid
      }
      outputLastReg := finalOutputBeat
      state := emitOutput
    }

    // Hold the calculated transfer until downstream accepts it.
    is(emitOutput) {
      when(io.out.fire) {
        when(outputLastReg) {
          axisIndex := 0.U
          groupIndex := 0.U
          outputIndex := 0.U
          currentMaximum := inputMinimum.S(inputWidth.W)
          currentNormalizationSum := 0.U
          outputLastReg := false.B
          state := maxRead
        }.otherwise {
          outputIndex := outputIndex + parallelism.U
          state := emitRead
        }
      }
    }
  }
}