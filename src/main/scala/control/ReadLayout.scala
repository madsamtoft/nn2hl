package control

import chisel3._
import chisel3.util.log2Ceil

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
