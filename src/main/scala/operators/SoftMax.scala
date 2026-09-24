package operators

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes._

class SoftMax(elements: Int, parallelism: Int, inputWidth: Int, outputWidth: Int, inputScale: Double,
              outputScale: Double, outputZeroPoint: Int, fractionalBits: Int = 24) extends Module {
  require(elements > 0)
  require(parallelism > 0)
  require(inputWidth > 0 && inputWidth <= 16)
  require(outputWidth > 0)
  require(inputScale > 0.0 && java.lang.Double.isFinite(inputScale))
  require(outputScale > 0.0 && java.lang.Double.isFinite(outputScale))
  require(fractionalBits > 0 && fractionalBits <= 52)

  private def counterWidth(size: Int): Int = math.max(1, log2Ceil(size))

  private val inputMinimum = -(BigInt(1) << (inputWidth - 1))
  private val outputMinimum = -(BigInt(1) << (outputWidth - 1))
  private val outputMaximum = (BigInt(1) << (outputWidth - 1)) - 1
  private val exponentialWidth = fractionalBits + 1
  private val sumWidth = fractionalBits + log2Ceil(elements) + 2
  private val fixedOne = BigInt(1) << fractionalBits
  private val probabilityLevels = BigInt(math.round(1.0 / outputScale))
  private val tableSize = 1 << inputWidth

  require(BigInt(outputZeroPoint) >= outputMinimum)
  require(BigInt(outputZeroPoint) <= outputMaximum)
  require(probabilityLevels > 0)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TensorBeat(parallelism, inputWidth)))
    val out = Decoupled(new TensorBeat(parallelism, outputWidth))
  })

  // exp(-difference * inputScale), stored using fractionalBits fractional bits.
  // The difference ranges from zero to 2^inputWidth - 1.
  private val exponentialTable = VecInit(
    (0 until tableSize).map { difference =>
      val exponential = math.exp(-difference.toDouble * inputScale)
      BigInt(math.round(exponential * fixedOne.toDouble)).U(exponentialWidth.W)
    }
  )

  val inputBuffer = Reg(Vec(elements, SInt(inputWidth.W)))
  val exponentialBuffer = Reg(Vec(elements, UInt(exponentialWidth.W)))

  val collect :: expSum :: emit :: Nil = Enum(3)
  val state = RegInit(collect)

  val inputIndex = RegInit(0.U(counterWidth(elements).W))
  val workIndex = RegInit(0.U(counterWidth(elements).W))
  val outputIndex = RegInit(0.U(counterWidth(elements).W))

  val maximum = RegInit(inputMinimum.S(inputWidth.W))
  val normalizationSum = RegInit(0.U(sumWidth.W))

  // Input collection
  io.in.ready := state === collect

  val finalInputBeat = inputIndex +& parallelism.U >= elements.U
  val inputBeatMaximum = (0 until parallelism).map { lane =>
    val elementIndex = inputIndex +& lane.U
    val validLane = elementIndex < elements.U

    Mux(validLane, io.in.bits.data(lane), inputMinimum.S(inputWidth.W))
  }.reduce { (left, right) => Mux(left > right, left, right) }

  when(io.in.fire) {
    assert(io.in.bits.last === finalInputBeat, "TensorBeat.last does not match the SoftMax input shape")

    for (lane <- 0 until parallelism) {
      val elementIndex = inputIndex +& lane.U
      val validLane = elementIndex < elements.U
      val safeIndex = Mux(validLane, elementIndex, 0.U)

      assert(io.in.bits.laneValid(lane) === validLane, "TensorBeat.laneValid does not match the SoftMax input shape")

      when(validLane) {
        inputBuffer(safeIndex) := io.in.bits.data(lane)
      }
    }

    maximum := Mux(inputBeatMaximum > maximum, inputBeatMaximum, maximum)

    when(finalInputBeat) {
      inputIndex := 0.U
      workIndex := 0.U
      normalizationSum := 0.U
      state := expSum
    }.otherwise {
      inputIndex := inputIndex + parallelism.U
    }
  }

  //Exponential calculation and accumulation
  val finalWorkBeat = workIndex +& parallelism.U >= elements.U
  val laneExponentials = Wire(Vec(parallelism, UInt(exponentialWidth.W)))
  for (lane <- 0 until parallelism) {
    val elementIndex = workIndex +& lane.U
    val validLane = elementIndex < elements.U
    val safeIndex = Mux(validLane, elementIndex, 0.U)
    val inputValue = Mux(validLane, inputBuffer(safeIndex), maximum)

    // The expanded subtraction is required because an INT8 difference can range from zero to 255.
    val difference = (maximum -& inputValue).asUInt
    val tableIndex = difference(inputWidth - 1, 0)
    laneExponentials(lane) := Mux(validLane, exponentialTable(tableIndex), 0.U)
  }

  val beatSum = laneExponentials.foldLeft(0.U(sumWidth.W)) { (sum, exponential) => sum + exponential }
  when(state === expSum) {
    for (lane <- 0 until parallelism) {
      val elementIndex = workIndex +& lane.U
      val validLane = elementIndex < elements.U
      val safeIndex = Mux(validLane, elementIndex, 0.U)
      when(validLane) {
        exponentialBuffer(safeIndex) := laneExponentials(lane)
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
  val finalOutputBeat = outputIndex +& parallelism.U >= elements.U

  /*
   * Prevent an inactive combinational divider from seeing zero before the
   * normalization sum has been calculated.
   */
  val safeNormalizationSum = Mux(normalizationSum === 0.U, 1.U, normalizationSum)

  io.out.valid := state === emit
  io.out.bits.last := finalOutputBeat

  for (lane <- 0 until parallelism) {
    val elementIndex = outputIndex +& lane.U
    val validLane = elementIndex < elements.U
    val safeIndex = Mux(validLane, elementIndex, 0.U)
    val exponential = Mux(validLane, exponentialBuffer(safeIndex), 0.U)

    // probabilityLevels is normally 127 for signed INT8 SoftMax output: round(exponential * 127 / normalizationSum)
    val numerator = exponential * probabilityLevels.U
    val quotient = numerator / safeNormalizationSum
    val remainder = numerator % safeNormalizationSum

    // Round to nearest, ties to even.
    val twiceRemainder = remainder << 1

    val roundUp = twiceRemainder.asUInt > safeNormalizationSum || (
      twiceRemainder === safeNormalizationSum && quotient(0))

    val rounded = quotient +& roundUp.asUInt
    val shifted = rounded.zext + outputZeroPoint.S
    val outputValue = Wire(SInt(outputWidth.W))
    when(!validLane) {
      outputValue := 0.S
    }.elsewhen(shifted < outputMinimum.S) {
      outputValue := outputMinimum.S(outputWidth.W)
    }.elsewhen(shifted > outputMaximum.S) {
      outputValue := outputMaximum.S(outputWidth.W)
    }.otherwise {
      outputValue := shifted
    }
    io.out.bits.data(lane) := outputValue
    io.out.bits.laneValid(lane) := validLane
  }

  // Only advance while the consumer accepts the current output beat.
  // Keeps data, laneValid and last stable during backpressure.
  when(io.out.fire) {
    when(finalOutputBeat) {
      inputIndex := 0.U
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