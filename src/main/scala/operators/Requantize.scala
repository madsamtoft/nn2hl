package operators

import chisel3._
import chisel3.util.{Mux1H, PopCount, RegEnable}
import config.NumericalPrecision
import interfaces.TensorStreamIO
import operators.common.QuantizedMath.{signedMaximum, signedMinimum}

case class RequantizeFormat(inputWidth: Int, outputWidth: Int, scale: Double,
                            outputZeroPoint: Int, inputZeroPoint: Int) {
  require(inputWidth > 0 && outputWidth > 0 && scale > 0.0)
}

class Requantize(inputWidth: Int, outputWidth: Int, scale: Double, outputZeroPoint: Int,
                 fractionalBits: Int = NumericalPrecision.Default.requantizeFractionalBits,
                 inputZeroPoint: Int = 0)
  extends RequantizePipeline(Seq(RequantizeFormat(inputWidth, outputWidth, scale, outputZeroPoint, inputZeroPoint)),
    fractionalBits)

/** One arithmetic pipeline per lane and requantization position. A one-hot launch
  * selects the constants before the first packet and holds them through drain.
  */
class SharedRequantize(formats: Seq[RequantizeFormat], fractionalBits: Int)
  extends RequantizePipeline(formats, fractionalBits) {
  require(formats.size > 1)
  val busy = IO(Output(Bool()))
  busy := inputValidReg || validReg
}

/** Both variants have two elastic slots and accept one packet per clock. */
abstract class RequantizePipeline(formats: Seq[RequantizeFormat], fractionalBits: Int) extends Module {
  require(formats.nonEmpty && fractionalBits >= 2)
  private val inputWidth = formats.map(_.inputWidth).max
  private val outputWidth = formats.map(_.outputWidth).max
  val io = IO(new TensorStreamIO(1, inputWidth, outputWidth))
  val launch = if (formats.size > 1) Some(IO(Input(Vec(formats.size, Bool())))) else None

  protected val inputValidReg = RegInit(false.B)
  protected val validReg = RegInit(false.B)
  launch.foreach { select =>
    when(select.asUInt.orR) {
      assert(PopCount(select) === 1.U && !inputValidReg && !validReg && !io.in.valid,
        "Requantization parameters may change only between drained stages")
    }
  }

  // Size signed constants before selection, including the positive multiplier's sign bit.
  private def parameter(values: Seq[BigInt]): SInt = {
    val width = values.map(_.bitLength).max + 1
    val literals = values.map(_.S(width.W))
    if (values.distinct.size == 1) literals.head
    else RegEnable(Mux1H(launch.get, literals), launch.get.asUInt.orR)
  }
  private val multipliers = formats.map { f =>
    val value = BigInt(Math.round(f.scale * (1L << fractionalBits)))
    require(value > 0, s"Scale ${f.scale} is too small to represent")
    value
  }
  private val multiplier = parameter(multipliers)
  private val inputZeroPoint = parameter(formats.map(f => BigInt(f.inputZeroPoint)))
  private val outputZeroPoint = parameter(formats.map(f => BigInt(f.outputZeroPoint)))
  private val minimum = parameter(formats.map(f => signedMinimum(f.outputWidth)))
  private val maximum = parameter(formats.map(f => signedMaximum(f.outputWidth)))

  private val inputLaneValidReg = Reg(Bool())
  private val inputLastReg = Reg(Bool())
  private val arithmeticReady = !validReg || io.out.ready
  io.in.ready := !inputValidReg || arithmeticReady
  io.out.valid := validReg

  // A wide activation may use a small coefficient, and vice versa. For
  // symmetric inputs, order operands before the input registers when doing so
  // reduces the smaller multiplier port. The launch selection is off the DSP path.
  private val widths = formats.zip(multipliers).map { case (f, m) => (f.inputWidth, m.bitLength + 1) }
  private val narrowWidth = widths.map { case (x, y) => x min y }.max
  private val symmetric = formats.forall(_.inputZeroPoint == 0)
  private val product = if (symmetric && narrowWidth < (inputWidth min multiplier.getWidth)) {
    val select = launch.get
    val swap = RegEnable(Mux1H(select, widths.map { case (x, y) => (x < y).B }), select.asUInt.orR)
    val wide = Mux(swap, multiplier, io.in.bits.data(0))
    val narrow = Wire(SInt(narrowWidth.W))
    narrow := Mux(swap, io.in.bits.data(0), multiplier)
    RegEnable(wide, io.in.fire) * RegEnable(narrow, io.in.fire)
  } else {
    val inputDataReg = RegEnable(io.in.bits.data(0), io.in.fire)
    val centered = if (symmetric) inputDataReg else inputDataReg -& inputZeroPoint
    centered * multiplier
  }

  when(io.in.ready) {
    inputValidReg := io.in.valid
    when(io.in.valid) {
      inputLaneValidReg := io.in.bits.laneValid(0)
      inputLastReg := io.in.bits.last
    }
  }
  when(arithmeticReady) { validReg := inputValidReg }
  io.out.bits.laneValid(0) := RegEnable(inputLaneValidReg, arithmeticReady)
  io.out.bits.last := RegEnable(inputLastReg, arithmeticReady)

  // Register the full shared product at the multiplier output, before sticky-bit
  // reduction. Dedicated constant multipliers retain their compact register cut.
  private val capture = arithmeticReady && inputValidReg
  private val roundingInput = if (launch.isDefined) RegEnable(product, capture) else product
  private val extended = roundingInput.pad(math.max(roundingInput.getWidth, fractionalBits + 1))
  private val integer = (extended >> fractionalBits).asSInt
  private val guard = extended(fractionalBits - 1)
  private val sticky = extended(fractionalBits - 2, 0).orR
  private val increment = guard && (sticky || integer(0))
  private val integerPart = if (launch.isDefined) integer else RegEnable(integer, capture)
  private val roundUp = if (launch.isDefined) increment else RegEnable(increment, capture)
  private val rounded = integerPart +& Mux(roundUp, 1.S, 0.S)
  private val shifted = rounded +& outputZeroPoint
  io.out.bits.data(0) := Mux(shifted < minimum, minimum, Mux(shifted > maximum, maximum, shifted))
}
