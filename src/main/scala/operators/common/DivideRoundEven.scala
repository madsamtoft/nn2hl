package operators.common

import chisel3._
import chisel3.util._

class DivideRoundEven(numeratorWidth: Int, denominatorWidth: Int, quotientWidth: Int) extends Module {
  private val remainderWidth = denominatorWidth + 1
  private val internalQuotientWidth = numeratorWidth

  val io = IO(new Bundle {
    val start = Input(Bool())

    val numerator = Input(UInt(numeratorWidth.W))
    val denominator = Input(UInt(denominatorWidth.W))

    val result = Output(UInt((quotientWidth).W))
    val valid = Output(Bool())
    val busy = Output(Bool())
  })

  val numeratorReg = Reg(UInt(numeratorWidth.W))
  val denominatorReg = Reg(UInt(denominatorWidth.W))
  val quotientReg = Reg(UInt(internalQuotientWidth.W))
  val remainderReg = RegInit(0.U(remainderWidth.W))

  val bitIndex = RegInit(0.U(math.max(1, log2Ceil(numeratorWidth)).W))

  val busy = RegInit(false.B)
  val valid = RegInit(false.B)

  val result = RegInit(0.U((quotientWidth).W))

  io.busy := busy
  io.valid := valid
  io.result := result

  valid := false.B

  when(io.start && !busy) {
    assert(io.denominator =/= 0.U, "DivideRoundEven denominator must not be zero")
    numeratorReg := io.numerator
    denominatorReg := io.denominator

    quotientReg := 0.U
    remainderReg := 0.U

    bitIndex := (numeratorWidth - 1).U
    busy := true.B
  }

  when(busy) {
    // Consume the numerator MSB first. Shift the existing registers instead of
    // selecting a numerator bit and decoding a quotient write on every cycle.
    val shiftedRemainder = Cat(remainderReg(remainderWidth - 2, 0), numeratorReg(numeratorWidth - 1))
    val subtract = shiftedRemainder >= denominatorReg
    val nextRemainder = Mux(subtract, shiftedRemainder - denominatorReg, shiftedRemainder)
    val nextQuotient = Wire(UInt(internalQuotientWidth.W))
    nextQuotient := (quotientReg << 1) | subtract.asUInt

    numeratorReg := numeratorReg << 1
    remainderReg := nextRemainder
    quotientReg := nextQuotient

    when(bitIndex === 0.U) {
      val twiceRemainder = (nextRemainder << 1).asUInt
      val roundUp = (twiceRemainder > denominatorReg) || ((twiceRemainder === denominatorReg) && nextQuotient(0))
      val roundedQuotient = Wire(UInt((internalQuotientWidth + 1).W))
      roundedQuotient := nextQuotient +& roundUp.asUInt

      assert(roundedQuotient < (BigInt(1) << quotientWidth).U)

      result := roundedQuotient(quotientWidth - 1, 0)
      busy := false.B
      valid := true.B
    }.otherwise {
      bitIndex := bitIndex - 1.U
    }
  }
}
