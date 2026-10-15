package control

import chisel3._
import chisel3.util.log2Ceil

/** Elaboration-time form of ReadLayout, independent of the tensor's logical shape. */
sealed trait StorageLayout {
  def channelStride(shape: Seq[Int]): Option[Int] = this match {
    case StorageLayout.Packed => None
    case StorageLayout.ChannelSpaced(elements, stride) =>
      require(shape.length > 1 && shape.tail.product == elements,
        "Window traversal requires one physical block per logical channel")
      Some(stride)
  }
}
object StorageLayout {
  case object Packed extends StorageLayout
  case class ChannelSpaced(channelElements: Int, channelStride: Int) extends StorageLayout {
    require(channelElements > 0 && channelStride > channelElements)
  }
  def convolution(p: Window): StorageLayout = {
    val elements = p.outputHeight * p.outputWidth
    val stride = math.max(p.height * p.width, elements)
    if (stride == elements || p.outChannels == 1) Packed else ChannelSpaced(elements, stride)
  }
}

/** Stored input channel layout supplied by the executor to address controllers. */
class ReadLayout(capacity: Int) extends Bundle {
  private val countBits = math.max(1, log2Ceil(capacity + 1))
  val spaced = Bool()
  val channelElements = UInt(countBits.W)
  val channelStride = UInt(countBits.W)
}
object ReadLayout {
  def physical(address: UInt, layout: ReadLayout): UInt = {
    val plane = Mux(layout.spaced, layout.channelElements, 1.U)
    Mux(layout.spaced, (address / plane) * layout.channelStride + address % plane, address)
  }
}
