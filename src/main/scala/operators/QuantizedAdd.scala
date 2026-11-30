package operators

import chisel3._
import chisel3.experimental.{ChiselAnnotation, annotate}
import firrtl.AttributeAnnotation
import interfaces.TensorStreamIO
import model.AddNode
import operators.common.QuantizedMath.clampSigned

/** Both operands belong to one accepted transaction; round only their widened sum. */
class QuantizedAdd(node: AddNode, fractionalBits: Int, pipelineOperands: Boolean = false) extends Module {
  require(fractionalBits >= 2 && fractionalBits <= 52)
  val io = IO(new TensorStreamIO(1, node.input1.bits, node.output.bits))
  val skip = IO(Input(SInt(node.input2.bits.W)))
  private val valid = RegInit(false.B)
  private val step = !valid || io.out.ready
  private val operandValid = if (pipelineOperands) Some(RegInit(false.B)) else None
  private val operands = if (pipelineOperands) Some(Reg(chiselTypeOf(io.in.bits))) else None
  private val skipOperand = if (pipelineOperands) Some(Reg(SInt(node.input2.bits.W))) else None
  io.in.ready := operandValid.map(v => !v || step).getOrElse(step)
  operandValid.foreach { v =>
    when(io.in.ready) {
      v := io.in.valid
      when(io.in.valid) { operands.get := io.in.bits; skipOperand.get := skip }
    }
    // Keep both accepted operands before arithmetic, including during stalls.
    // Retain this physical boundary instead of absorbing it into arithmetic.
    Seq(operands.get.data(0), skipOperand.get).foreach { data =>
      annotate(new ChiselAnnotation { override def toFirrtl: AttributeAnnotation =
        AttributeAnnotation(data.toTarget, "dont_touch = \"yes\"") })
    }
  }
  private val input = operands.getOrElse(io.in.bits)
  private val inputValid = operandValid.getOrElse(io.in.valid)
  def multiplier(scale: Double): SInt = {
    val value = BigInt(math.floor(scale / node.output.scale * math.pow(2, fractionalBits) + 0.5).toLong)
    require(value > 0 && value < BigInt(Long.MaxValue), "Add ratio is outside the supported fixed-point range")
    value.S((value.bitLength + 1).W)
  }
  def product(value: SInt, zeroPoint: Int, scale: Double, roundingBias: BigInt = BigInt(0)): SInt = {
    val coefficient = multiplier(scale)
    val centered = value -& zeroPoint.S
    if (value.getWidth == 8) {
      // An exact unary function of eight input bits has bounded lookup depth.
      // Keep every product bit; rounding still occurs only after the widened sum.
      val productWidth = centered.getWidth + coefficient.getWidth
      val width = if (roundingBias == 0) productWidth else math.max(productWidth + 1, fractionalBits + 2)
      val table = VecInit((-128 until 128).map { input =>
        (((BigInt(input) - zeroPoint) * coefficient.litValue) + roundingBias).S(width.W)
      })
      table(value.asUInt ^ 128.U)
    } else {
      require(roundingBias == 0, "Rounding bias folding requires an INT8 lookup")
      centered * coefficient
    }
  }
  // Without exact half-way sums, round-to-even equals adding half before the
  // final shift. Prove this over the complete INT8 domain, then fold that bias
  // into one unrounded product lookup. Other domains retain the original path.
  val foldRounding = if (node.input1.bits == 8 && node.input2.bits == 8) {
    val mask = (BigInt(1) << fractionalBits) - 1
    val half = BigInt(1) << (fractionalBits - 1)
    val primaryCoefficient = multiplier(node.input1.scale).litValue
    val skipCoefficient = multiplier(node.input2.scale).litValue
    val primaryResidues = (-128 until 128).map { value =>
      ((BigInt(value) - node.input1.zeroPoint) * primaryCoefficient) & mask
    }.toSet
    val tiesPossible = (-128 until 128).exists { value =>
      primaryResidues((half - (BigInt(value) - node.input2.zeroPoint) * skipCoefficient) & mask)
    }
    !tiesPossible
  } else false
  val primaryProduct = product(input.data(0), node.input1.zeroPoint, node.input1.scale,
    if (foldRounding) BigInt(1) << (fractionalBits - 1) else BigInt(0))
  val skipProduct = product(skipOperand.getOrElse(skip), node.input2.zeroPoint, node.input2.scale)
  val sum = (primaryProduct +& skipProduct).pad(fractionalBits + 2)
  val integer = sum >> fractionalBits
  val roundUp = if (foldRounding) false.B else
    sum(fractionalBits - 1) && (sum(fractionalBits - 2, 0).orR || integer(0))
  val shifted = (integer +& roundUp.asUInt.zext) +& node.output.zeroPoint.S
  val activated = if (node.activation.isDefined) Mux(shifted < node.output.zeroPoint.S, node.output.zeroPoint.S, shifted)
    else shifted
  io.out.valid := valid
  val payload = Reg(chiselTypeOf(io.out.bits))
  when(step) {
    valid := inputValid
    when(inputValid) {
      payload.data(0) := clampSigned(activated, node.output.bits)
      payload.laneValid := input.laneValid
      payload.last := input.last
    }
  }
  io.out.bits := payload
}
