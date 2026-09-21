package operators

import chisel3._
import topHelper.DataTypes._
import topHelper.TensorUtils._

/** Applies ReLU element-wise to a tensor of arbitrary shape.
 *
 * The tensor is represented as a flattened Vec while `shape`
 * describes its logical dimensions.
 */
class ReLu(shape: Seq[Int]) extends Module {
  require(shape.nonEmpty, "ReLU shape must not be empty")
  require(shape.forall(_ > 0), "ReLU dimensions must be positive")

  val io = IO(new Bundle {
    val in  = Input(tensor(shape, SInt(accumulatorBitWidth.W)))
    val out = Output(tensor(shape, SInt(accumulatorBitWidth.W)))
  })

  private def applyReLU(in: Data, out: Data): Unit =
    (in, out) match {
      case (inValue: SInt, outValue: SInt) =>
        outValue := Mux(inValue < 0.S, 0.S(accumulatorBitWidth.W), inValue)
      case (inVec: Vec[_], outVec: Vec[_]) =>
        inVec.getElements.zip(outVec.getElements).foreach { case (inElement, outElement) => applyReLU(inElement, outElement) }
      case _ =>
        throw new IllegalArgumentException("Unsupported ReLU tensor structure")
    }

  applyReLU(io.in, io.out)
}