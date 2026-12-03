package operators

import chisel3._
import chisel3.util._

import config.NumericalPrecision
import interfaces.{TraversalOperatorIO, StreamChecks}
import stream.TensorStream._
import operators.common.QuantizedMath._
import operators.common.DivideRoundEven
import config.Verification

/** Softmax over one logical vector; reductionWidth values contribute to each reduction packet. */
class Softmax(inputShape: Seq[Int], axis: Int, reductionWidth: Int, inputWidth: Int, outputWidth: Int, inputScale: Double,
              outputScale: Double, outputZeroPoint: Int,
              fractionalBits: Int = NumericalPrecision.Default.softmaxFractionalBits) extends Module {
  require(inputShape.nonEmpty)
  require(axis >= 0 && axis < inputShape.length)
  require(reductionWidth > 0)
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

  private val inputMinimum = signedMinimum(inputWidth)
  private val outputMinimum = signedMinimum(outputWidth)
  private val outputMaximum = signedMaximum(outputWidth)

  private val exponentialWidth = fractionalBits + 1
  private val sumWidth = fractionalBits + log2Ceil(axisSize max 2) + 2

  private val probabilityLevels = BigInt(math.round(1.0 / outputScale))
  private val probabilityWidth = math.max(1, probabilityLevels.bitLength)
  private val numeratorWidth = exponentialWidth + probabilityWidth

  private val exponentialValues = generateExponential(inputWidth, inputScale, fractionalBits)
  private val exponentialTable = VecInit(exponentialValues.map(_.U(exponentialWidth.W)))

  require(BigInt(outputZeroPoint) >= outputMinimum)
  require(BigInt(outputZeroPoint) <= outputMaximum)
  require(probabilityLevels > 0)

  val io = IO(new TraversalOperatorIO(reductionWidth, inputWidth, outputWidth))

  /*
   * SoftMax requires three passes:
   *
   *   maxRead -> maxProcess
   *   expRead -> expProcess
   *   emitRead -> emitCompute -> emitOutput
   *
   * emitCompute stores the result before emitOutput so downstream
   * backpressure does not depend on the input stream retaining consumed data.
   */
  private val maxRead :: maxProcess :: expRead :: expProcess :: emitRead :: emitCompute :: emitDivideWait :: emitOutput :: Nil = Enum(8)

  val state = RegInit(maxRead)
  val outputIndex = RegInit(0.U(counterWidth(numElements).W))
  val maxima = Reg(Vec(numGroups, SInt(inputWidth.W)))
  val normalizationSums = Reg(Vec(numGroups, UInt(sumWidth.W)))
  val currentMaximum = RegInit(inputMinimum.S(inputWidth.W))
  val currentNormalizationSum = RegInit(0.U(sumWidth.W))

  // Output register allows stream backpressure during emitOutput.
  // emitCompute initializes the entire payload before emitOutput can expose it.
  val outputDataReg = Reg(Vec(reductionWidth, SInt(outputWidth.W)))
  val outputLaneValidReg = Reg(Vec(reductionWidth, Bool()))
  val outputLastReg = Reg(Bool())

  // Arithmetic group/output indices address only reduction state, never TensorMemory.
  val groupIndex = RegInit(0.U(counterWidth(numGroups).W))
  // Counter to check ordering
  private val axisIndex = if (Verification.enabled) Some(RegInit(0.U(counterWidth(axisSize).W))) else None


  private val operands = Reg(new Bundle {
    val data = Vec(reductionWidth, SInt(inputWidth.W))
    val laneValid = Vec(reductionWidth, Bool())
    val endGroup = Bool()
    val last = Bool()
  })
  io.in.ready := (state === maxRead) || (state === expRead) || (state === emitRead)
  private val readFire = io.in.fire
  when(readFire) {
    operands.data := io.in.bits.data
    operands.laneValid := io.in.bits.laneValid
    operands.endGroup := io.in.bits.endGroup
    operands.last := io.in.bits.last
    when(state === maxRead || state === expRead) {
      axisIndex.foreach { index =>
        assert(io.in.bits.first === (index === 0.U), "Reduction group starts out of order")
        assert(io.in.bits.endGroup === finalPacket(index, reductionWidth, axisSize), "Reduction group ends out of order")
      }
      assert(!io.in.bits.last, "Only the final probability pass may complete the traversal")
    }
  }

  // Maximum
  val finalAxisPacket = operands.endGroup
  val packetMaximum = (0 until reductionWidth).map { lane =>
    Mux(operands.laneValid(lane), operands.data(lane).asSInt, inputMinimum.S(inputWidth.W))
  }.reduce { (left, right) =>
    Mux(left > right, left, right)
  }

  // Exponentials + normalization sum
  val groupMaximum = maxima(groupIndex)
  val laneExponentials = Wire(Vec(reductionWidth, UInt(exponentialWidth.W)))
  for (lane <- 0 until reductionWidth) {
    val inputValue = Mux(operands.laneValid(lane), operands.data(lane).asSInt, groupMaximum)

    // Expanded subtraction is needed because an INT8 difference can range from 0 to 255.
    val difference = (groupMaximum -& inputValue).asUInt
    val tableIndex = difference(inputWidth - 1, 0)
    laneExponentials(lane) := Mux(operands.laneValid(lane), exponentialTable(tableIndex), 0.U)
  }

  val packetSum = laneExponentials.foldLeft(0.U(sumWidth.W)) {
    (sum, exponential) => sum + exponential
  }

  // Probability calculation
  val finalOutputPacket = operands.last

  // Registered output
  io.out.valid := state === emitOutput
  io.out.bits.data := outputDataReg
  io.out.bits.laneValid := outputLaneValidReg
  io.out.bits.last := outputLastReg

  // Divider
  val dividers = Seq.fill(reductionWidth) { Module(new DivideRoundEven(numeratorWidth, sumWidth, probabilityWidth)) }
  val dividerNumerators = Wire(Vec(reductionWidth, UInt(numeratorWidth.W)))
  val dividerDenominators = Wire(Vec(reductionWidth, UInt(sumWidth.W)))
  val emitLaneValid = Wire(Vec(reductionWidth, Bool()))

  for (lane <- 0 until reductionWidth) {
    val address = laneAddress(outputIndex, lane, numElements)
    val flatIndex = outputIndex +& lane.U

    // Prevent an invalid final lane from indexing maxima/normalizationSums out of range.
    val safeFlatIndex = Mux(address.valid, flatIndex, 0.U)
    val outer = safeFlatIndex / (axisSize * innerSize).U
    val inner = safeFlatIndex % innerSize.U
    val group = outer * innerSize.U + inner

    val maximum = maxima(group)
    val normalizationSum = normalizationSums(group)
    val safeNormalizationSum = Mux(normalizationSum === 0.U, 1.U, normalizationSum)

    val inputValue = Mux(operands.laneValid(lane), operands.data(lane).asSInt, maximum)
    val difference = (maximum -& inputValue).asUInt
    val tableIndex = difference(inputWidth - 1, 0)
    val exponential = Mux(operands.laneValid(lane), exponentialTable(tableIndex), 0.U)

    dividerNumerators(lane) := exponential * probabilityLevels.U(probabilityWidth.W)
    dividerDenominators(lane) := safeNormalizationSum
    emitLaneValid(lane) := operands.laneValid(lane)

    dividers(lane).io.numerator := dividerNumerators(lane)
    dividers(lane).io.denominator := dividerDenominators(lane)
    dividers(lane).io.start := state === emitCompute
  }

  val divideDone = dividers.map(_.io.valid).reduce(_ && _)

  // Controller
  switch(state) {
    // Request the current group of input numElements.
    is(maxRead) {
      when(readFire) {
        state := maxProcess
      }
    }

    // Process the registered input packet.
    is(maxProcess) {
      val nextMaximum = Mux(packetMaximum > currentMaximum, packetMaximum, currentMaximum)
      when(finalAxisPacket) {
        maxima(groupIndex) := nextMaximum
        axisIndex.foreach(_ := 0.U)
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
        axisIndex.foreach(index => index := index + reductionWidth.U)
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
      val nextSum = currentNormalizationSum + packetSum
      when(finalAxisPacket) {
        assert(nextSum =/= 0.U, "SoftMax normalization sum must not be zero")
        normalizationSums(groupIndex) := nextSum
        axisIndex.foreach(_ := 0.U)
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
        axisIndex.foreach(index => index := index + reductionWidth.U)
        state := expRead
      }
    }

    // Consume the final row-major traversal pass.
    is(emitRead) {
      when(readFire) {
        state := emitCompute
      }
    }

    // Calculate probabilities and register them
    is(emitCompute) {
      for (lane <- 0 until reductionWidth) {
        outputLaneValidReg(lane) := emitLaneValid(lane)
      }
      outputLastReg := finalOutputPacket
      state := emitDivideWait
    }

    is(emitDivideWait) {
      when(divideDone) {
        for (lane <- 0 until reductionWidth) {
          val rounded = dividers(lane).io.result
          val shifted = rounded.zext + outputZeroPoint.S
          outputDataReg(lane) := Mux(outputLaneValidReg(lane), clampSigned(shifted, outputWidth), 0.S)
        }
        state := emitOutput
      }
    }

    // Hold the calculated transfer until downstream accepts it.
    is(emitOutput) {
      when(io.out.fire) {
        when(outputLastReg) {
          axisIndex.foreach(_ := 0.U)
          groupIndex := 0.U
          outputIndex := 0.U
          currentMaximum := inputMinimum.S(inputWidth.W)
          currentNormalizationSum := 0.U
          outputLastReg := false.B
          state := maxRead
        }.otherwise {
          outputIndex := outputIndex + reductionWidth.U
          state := emitRead
        }
      }
    }
  }
  StreamChecks.assertStable(io.out)
}
