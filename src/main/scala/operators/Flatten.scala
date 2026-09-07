package operators

import chisel3._
import chisel3.util._

/** Flattens a [channels][height][width] tensor into a one-dimensional vector.
  * Preserves signed values in channel, row, column order, with columns varying fastest.
  * Dimensions and bit width are set when generating the hardware. Flattening uses
  * only combinational wiring, with no registers or added clock cycles.
  */
class Flatten(channels: Int, height: Int, width: Int, bitWidth: Int) extends Module{
  require(channels > 0 && height > 0 && width > 0)
  require(bitWidth > 0)

  private val numElements = channels * height * width

  val io = IO(new Bundle {
    val in = Input(Vec(channels, Vec(height, Vec(width, SInt(bitWidth.W)))))
    val out = Output(Vec(numElements, SInt(bitWidth.W)))
  })

  for {c <- 0 until channels
       h <- 0 until height
       w <- 0 until width
  } {
    val index = c * height * width + h * width + w
    io.out(index) := io.in(c)(h)(w)
  }

}
