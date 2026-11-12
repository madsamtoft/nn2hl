package operators

import chisel3._
import interfaces.TensorStreamIO
import model.AddNode
import operators.common.QuantizedMath.clampSigned

/** Both operands belong to one accepted transaction; round only their widened sum. */
class QuantizedAdd(node: AddNode, fractionalBits: Int) extends Module {
  require(fractionalBits >= 2 && fractionalBits <= 52)
  val io = IO(new TensorStreamIO(1, node.input1.bits, node.output.bits))
  val skip = IO(Input(SInt(node.input2.bits.W)))
  def multiplier(scale: Double): SInt = {
    val value = BigInt(math.floor(scale / node.output.scale * math.pow(2, fractionalBits) + 0.5).toLong)
    require(value > 0 && value < BigInt(Long.MaxValue), "Add ratio is outside the supported fixed-point range")
    value.S((value.bitLength + 1).W)
  }
  val primaryProduct = (io.in.bits.data(0) -& node.input1.zeroPoint.S) * multiplier(node.input1.scale)
  val skipProduct = (skip -& node.input2.zeroPoint.S) * multiplier(node.input2.scale)
  val sum = (primaryProduct +& skipProduct).pad(fractionalBits + 2)
  val integer = sum >> fractionalBits
  val roundUp = sum(fractionalBits - 1) && (sum(fractionalBits - 2, 0).orR || integer(0))
  val shifted = (integer +& roundUp.asUInt.zext) +& node.output.zeroPoint.S
  val activated = if (node.activation.isDefined) Mux(shifted < node.output.zeroPoint.S, node.output.zeroPoint.S, shifted)
    else shifted
  val valid = RegInit(false.B)
  io.in.ready := !valid || io.out.ready
  io.out.valid := valid
  val payload = Reg(chiselTypeOf(io.out.bits))
  when(io.in.ready) {
    valid := io.in.valid
    when(io.in.valid) {
      payload.data(0) := clampSigned(activated, node.output.bits)
      payload.laneValid := io.in.bits.laneValid
      payload.last := io.in.bits.last
    }
  }
  io.out.bits := payload
}
