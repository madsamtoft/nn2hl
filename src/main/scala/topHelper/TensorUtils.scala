package topHelper

import chisel3._

object TensorUtils {

  def tensor(shape: Seq[Int], element: Data): Data =
    shape match {
      case Seq() =>
        element.cloneType

      case head +: tail =>
        Vec(head, tensor(tail, element))
    }
}