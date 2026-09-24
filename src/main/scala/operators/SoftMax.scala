package operators

import chisel3._
import chisel3.util._

import memory.TensorMemoryReadIO
import stream.TensorStream.{counterWidth, finalBeat, laneAddress}
import operators.common.QuantizedMath
import stream.TensorTransfer

class SoftMax(numElements: Int, parallelism: Int, inputWidth: Int, outputWidth: Int, inputScale: Double,
              outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {

  require(numElements > 0)
  require(parallelism > 0)
  require(inputWidth > 0 && inputWidth <= 16)
  require(outputWidth > 0)
  require(inputScale > 0.0 && java.lang.Double.isFinite(inputScale))
  require(outputScale > 0.0 && java.lang.Double.isFinite(outputScale))
  require(fractionalBits > 0 && fractionalBits <= 52)

  private val inputMinimum = QuantizedMath.signedMinimum(inputWidth)
  private val outputMinimum = QuantizedMath.signedMinimum(outputWidth)
  private val outputMaximum = QuantizedMath.signedMaximum(outputWidth)

  private val exponentialWidth = fractionalBits + 1
  private val sumWidth = fractionalBits + log2Ceil(numElements) + 2

  private val fixedOne = BigInt(1) << fractionalBits
  private val probabilityLevels = BigInt(math.round(1.0 / outputScale))
  private val tableSize = 1 << inputWidth

  require(BigInt(outputZeroPoint) >= outputMinimum)
  require(BigInt(outputZeroPoint) <= outputMaximum)
  require(probabilityLevels > 0)

  val io = IO(new Bundle {
    val in = new TensorMemoryReadIO(parallelism, numElements, inputWidth)
    val out = Decoupled(new TensorTransfer(parallelism, outputWidth))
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
  val workIndex = RegInit(0.U(counterWidth(numElements).W))
  val outputIndex = RegInit(0.U(counterWidth(numElements).W))
  val maximum = RegInit(inputMinimum.S(inputWidth.W))
  val normalizationSum = RegInit(0.U(sumWidth.W))

  // Output register allows Decoupled backpressure during emitOutput.
  val outputDataReg = RegInit(VecInit(Seq.fill(parallelism)(0.S(outputWidth.W))))
  val outputLaneValidReg = RegInit(VecInit(Seq.fill(parallelism)(false.B)))
  val outputLastReg = RegInit(false.B)

  // Request memory only during one of the read states.
  io.in.request := (state === maxRead) || (state === expRead) || (state === emitRead)

  val readFire = io.in.request && io.in.ready

  // Maximum and exponential passes use workIndex. Output pass uses outputIndex.
  val readIndex = Mux(state === emitRead, outputIndex, workIndex)

  // Generate sequential logical tensor addresses.
  for (lane <- 0 until parallelism) {
    val address = laneAddress(readIndex, lane, numElements)
    io.in.address(lane) := address.safeIndex
    io.in.enable(lane) := address.valid
  }

  // Keep TensorMemory until the final output transfer has actually been accepted.
  io.in.release := state === emitOutput && io.out.fire && outputLastReg

  // Maximum
  val finalWorkBeat = finalBeat(workIndex, parallelism, numElements)
  val beatMaximum = (0 until parallelism).map { lane =>
      val address = laneAddress(workIndex, lane, numElements)
      Mux(address.valid, io.in.data(lane), inputMinimum.S(inputWidth.W))
    }.reduce { (left, right) => Mux(left > right, left, right) }

  // Exponentials + normalization sum
  val laneExponentials = Wire(Vec(parallelism, UInt(exponentialWidth.W)))
  for (lane <- 0 until parallelism) {
    val address = laneAddress(workIndex, lane, numElements)
    val inputValue = Mux(address.valid, io.in.data(lane), maximum)

    // Expanded subtraction is needed because an INT8 difference can range from 0 to 255.
    val difference = (maximum -& inputValue).asUInt
    val tableIndex = difference(inputWidth - 1, 0)
    laneExponentials(lane) := Mux(address.valid, exponentialTable(tableIndex), 0.U)
  }

  val beatSum = laneExponentials.foldLeft(0.U(sumWidth.W)) { (sum, exponential) =>sum + exponential}

  // Probability calculation
  val finalOutputBeat = finalBeat(outputIndex, parallelism, numElements)
  val safeNormalizationSum = Mux(normalizationSum === 0.U, 1.U, normalizationSum)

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
      val nextMaximum = Mux(beatMaximum > maximum, beatMaximum, maximum)
      maximum := nextMaximum
      when(finalWorkBeat) {
        workIndex := 0.U
        normalizationSum := 0.U
        state := expRead
      }.otherwise {
        workIndex := workIndex + parallelism.U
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
      val nextSum = normalizationSum + beatSum
      normalizationSum := nextSum
      when(finalWorkBeat) {
        assert(nextSum =/= 0.U, "SoftMax normalization sum must not be zero")
        workIndex := 0.U
        outputIndex := 0.U
        state := emitRead
      }.otherwise {
        workIndex := workIndex + parallelism.U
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
          // Final output accepted: release TensorMemory and prepare for the next tensor.
          workIndex := 0.U
          outputIndex := 0.U
          maximum := inputMinimum.S(inputWidth.W)
          normalizationSum := 0.U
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