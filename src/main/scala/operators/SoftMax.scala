package operators

import chisel3._
import chisel3.util._
import memory.helper.StreamTypes.TensorBeat
import operators.helper.{QuantizedMath, TensorStreamIO}
import operators.helper.TensorStream._
import operators.operatorHelper._


class SoftMax(elements: Int, parallelism: Int, inputWidth: Int, outputWidth: Int, inputScale: Double,
              outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
  require(elements > 0)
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
  private val sumWidth = fractionalBits + log2Ceil(elements) + 2
  private val fixedOne = BigInt(1) << fractionalBits
  private val probabilityLevels = BigInt(math.round(1.0 / outputScale))
  private val tableSize = 1 << inputWidth

  require(BigInt(outputZeroPoint) >= outputMinimum)
  require(BigInt(outputZeroPoint) <= outputMaximum)
  require(probabilityLevels > 0)

  val io = IO(new TensorStreamIO(parallelism, inputWidth, outputWidth))

  // exp(-difference * inputScale), stored using fractionalBits fractional bits.
  // The difference ranges from zero to 2^inputWidth - 1.
  private val exponentialTable = VecInit(
    (0 until tableSize).map { difference =>
      val exponential = math.exp(-difference.toDouble * inputScale)
      BigInt(math.round(exponential * fixedOne.toDouble)).U(exponentialWidth.W)
    }
  )

  val exponentialBuffer = Reg(Vec(elements, UInt(exponentialWidth.W)))

  val collect :: expSum :: emit :: Nil = Enum(3)
  val state = RegInit(collect)

  val workIndex = RegInit(0.U(counterWidth(elements).W))
  val outputIndex = RegInit(0.U(counterWidth(elements).W))

  val maximum = RegInit(inputMinimum.S(inputWidth.W))
  val normalizationSum = RegInit(0.U(sumWidth.W))

  val inputCollector = Module(new TensorCollector(elements, parallelism, inputWidth))
  inputCollector.io.in.valid := io.in.valid && state === collect
  inputCollector.io.in.bits := io.in.bits
  io.in.ready := state === collect && inputCollector.io.in.ready

  val inputData = inputCollector.io.data

  val inputBeatMaximum = (0 until parallelism).map { lane =>
    Mux(io.in.bits.laneValid(lane), io.in.bits.data(lane), inputMinimum.S(inputWidth.W))
  }.reduce { (left, right) => Mux(left > right, left, right) }

  when(io.in.fire) {
    maximum := Mux(inputBeatMaximum > maximum, inputBeatMaximum, maximum)
    when(inputCollector.io.complete) {
      workIndex := 0.U
      normalizationSum := 0.U
      state := expSum
    }
  }

  //Exponential calculation and accumulation
  val finalWorkBeat = finalBeat(workIndex, parallelism, elements)
  val laneExponentials = Wire(Vec(parallelism, UInt(exponentialWidth.W)))
  for (lane <- 0 until parallelism) {
    val address = laneAddress(workIndex, lane, elements)
    val inputValue = Mux(address.valid, inputData(address.safeIndex), maximum)

    // The expanded subtraction is required because an INT8 difference can range from zero to 255.
    val difference = (maximum -& inputValue).asUInt
    val tableIndex = difference(inputWidth - 1, 0)
    laneExponentials(lane) := Mux(address.valid, exponentialTable(tableIndex), 0.U)
  }

  val beatSum = laneExponentials.foldLeft(0.U(sumWidth.W)) { (sum, exponential) => sum + exponential }
  when(state === expSum) {
    for (lane <- 0 until parallelism) {
      val address = laneAddress(workIndex, lane, elements)
      when(address.valid) {
        exponentialBuffer(address.safeIndex) := laneExponentials(lane)
      }
    }

    val nextSum = normalizationSum + beatSum
    normalizationSum := nextSum
    when(finalWorkBeat) {
      assert(nextSum =/= 0.U, "SoftMax normalization sum must not be zero")
      workIndex := 0.U
      outputIndex := 0.U
      state := emit
    }.otherwise {
      workIndex := workIndex + parallelism.U
    }
  }

  //Probability normalization and output
  val finalOutputBeat = finalBeat(outputIndex, parallelism, elements)
  inputCollector.io.release := state === emit && io.out.fire && finalOutputBeat

  // Prevent an inactive combinational divider from seeing zero before the
  // normalization sum has been calculated.
  val safeNormalizationSum = Mux(normalizationSum === 0.U, 1.U, normalizationSum)

  io.out.valid := state === emit
  io.out.bits.last := finalOutputBeat

  for (lane <- 0 until parallelism) {
    val address = laneAddress(outputIndex, lane, elements)
    val exponential = Mux(address.valid, exponentialBuffer(address.safeIndex), 0.U)

    // probabilityLevels is normally 127 for signed INT8 SoftMax output: round(exponential * 127 / normalizationSum)
    val numerator = exponential * probabilityLevels.U
    val rounded = QuantizedMath.divideRoundEven(numerator, safeNormalizationSum)
    val shifted = rounded.zext + outputZeroPoint.S
    io.out.bits.data(lane) := Mux(address.valid, QuantizedMath.clampSigned(shifted, outputWidth), 0.S)
    io.out.bits.laneValid(lane) := address.valid
  }

  // Only advance while the consumer accepts the current output beat.
  // Keeps data, laneValid and last stable during backpressure.
  when(io.out.fire) {
    when(finalOutputBeat) {
      workIndex := 0.U
      outputIndex := 0.U
      maximum := inputMinimum.S(inputWidth.W)
      normalizationSum := 0.U
      state := collect
    }.otherwise {
      outputIndex := outputIndex + parallelism.U
    }
  }
}