package fpga

import chisel3._
import chisel3.util._
import interfaces.StreamPort

private[fpga] object UartTiming {
  def cyclesPerBit(clockFrequencyHz: Int, baudRate: Int): Int = {
    require(clockFrequencyHz > 0 && baudRate > 0, "Clock frequency and baud rate must be positive")
    val cycles = math.round(clockFrequencyHz.toDouble / baudRate).toInt
    require(cycles >= 8, "UART requires at least eight clock cycles per bit")
    val relativeError = math.abs(clockFrequencyHz.toDouble / cycles / baudRate - 1.0)
    require(relativeError <= 0.02, "UART baud divisor error exceeds 2%; choose another clock or baud rate")
    cycles
  }
}

/** UART 8N1 receiver: LSB first, idle high, with a synchronized RX input. */
class UartRx(clockFrequencyHz: Int, baudRate: Int) extends Module {
  private val cycles = UartTiming.cyclesPerBit(clockFrequencyHz, baudRate)
  val io = IO(new Bundle {
    val rx = Input(Bool())
    val out = new StreamPort(UInt(8.W))
    val framingError = Output(Bool())
    val overrun = Output(Bool())
  })

  private val rxMeta = RegNext(io.rx, true.B)
  private val rxSync = RegNext(rxMeta, true.B)
  dontTouch(rxMeta)
  dontTouch(rxSync)

  private val idle :: start :: data :: stop :: Nil = Enum(4)
  private val state = RegInit(idle)
  private val timer = RegInit(0.U(math.max(1, log2Ceil(cycles)).W))
  private val bitIndex = RegInit(0.U(3.W))
  private val shift = RegInit(0.U(8.W))
  private val outputData = RegInit(0.U(8.W))
  private val outputValid = RegInit(false.B)
  private val framingError = RegInit(false.B)
  private val overrun = RegInit(false.B)

  io.out.bits := outputData
  io.out.valid := outputValid
  io.framingError := framingError
  io.overrun := overrun
  framingError := false.B
  overrun := false.B
  when(io.out.fire) { outputValid := false.B }

  switch(state) {
    is(idle) {
      when(!rxSync) {
        timer := (cycles / 2 - 1).U
        state := start
      }
    }
    is(start) {
      when(timer === 0.U) {
        when(!rxSync) {
          timer := (cycles - 1).U
          bitIndex := 0.U
          state := data
        }.otherwise { state := idle }
      }.otherwise { timer := timer - 1.U }
    }
    is(data) {
      when(timer === 0.U) {
        shift := Cat(rxSync, shift(7, 1))
        timer := (cycles - 1).U
        when(bitIndex === 7.U) { state := stop }.otherwise { bitIndex := bitIndex + 1.U }
      }.otherwise { timer := timer - 1.U }
    }
    is(stop) {
      when(timer === 0.U) {
        when(!rxSync) {
          framingError := true.B
        }.elsewhen(outputValid && !io.out.ready) {
          overrun := true.B
        }.otherwise {
          outputData := shift
          outputValid := true.B
        }
        state := idle
      }.otherwise { timer := timer - 1.U }
    }
  }
}

/** UART 8N1 transmitter. done pulses after the complete stop bit. */
class UartTx(clockFrequencyHz: Int, baudRate: Int) extends Module {
  private val cycles = UartTiming.cyclesPerBit(clockFrequencyHz, baudRate)
  val io = IO(new Bundle {
    val in = Flipped(new StreamPort(UInt(8.W)))
    val tx = Output(Bool())
    val busy = Output(Bool())
    val done = Output(Bool())
  })

  private val busy = RegInit(false.B)
  private val done = RegInit(false.B)
  private val shift = RegInit("b1111111111".U(10.W))
  private val timer = RegInit(0.U(math.max(1, log2Ceil(cycles)).W))
  private val bitIndex = RegInit(0.U(4.W))

  io.in.ready := !busy
  io.tx := Mux(busy, shift(0), true.B)
  io.busy := busy
  io.done := done
  done := false.B

  when(io.in.fire) {
    shift := Cat(1.U(1.W), io.in.bits, 0.U(1.W))
    timer := (cycles - 1).U
    bitIndex := 0.U
    busy := true.B
  }.elsewhen(busy) {
    when(timer === 0.U) {
      when(bitIndex === 9.U) {
        busy := false.B
        done := true.B
      }.otherwise {
        shift := Cat(1.U(1.W), shift(9, 1))
        timer := (cycles - 1).U
        bitIndex := bitIndex + 1.U
      }
    }.otherwise { timer := timer - 1.U }
  }
}
