import chisel3._
import chisel3.util._

class WeightMemory(
  weights: Seq[BigInt]
) extends Module {

  require(weights.nonEmpty)

  private val addrWidth =
    math.max(1, log2Ceil(weights.length))

  val io = IO(new Bundle {
    val readEnable =
      Input(Bool())

    val readAddress =
      Input(UInt(32.W))

    val readData =
      Output(SInt(8.W))
  })

  val memory =
    VecInit(
      weights.map { value =>
        value.S(8.W)
      }
    )

  val response =
    RegInit(0.S(8.W))

  when(io.readEnable) {

    assert(
      io.readAddress < weights.length.U,
      "WeightMemory address out of range"
    )

    response :=
      memory(io.readAddress(addrWidth - 1, 0))
  }

  io.readData := response
}