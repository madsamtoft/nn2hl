package control

import chisel3._
import chisel3.util.log2Ceil

/** One address at a time, pooling each channel independently. */
class PoolControl(p: PoolWindow, capacity: Int, physicalLayout: Boolean = false) extends Module {
  require(capacity >= p.elements)
  private def counterWidth(elements: Int): Int = math.max(1, log2Ceil(elements))
  val io = IO(new Bundle {
    val inputLayout = if (physicalLayout) Some(Input(new ReadLayout(capacity))) else None
    val start = Input(Bool())
    val advance = Input(Bool())
    val address = Output(UInt(counterWidth(capacity).W))
    val valid = Output(Bool())
    val padding = Output(Bool())
    val first = Output(Bool())
    val endGroup = Output(Bool())
    val last = Output(Bool())
  })

  private val busy = RegInit(false.B)
  private val channel = RegInit(0.U(counterWidth(p.channels).W))
  private val outputY = RegInit(0.U(counterWidth(p.outputHeight).W))
  private val outputX = RegInit(0.U(counterWidth(p.outputWidth).W))
  private val kernelY = RegInit(0.U(counterWidth(p.kernel(0)).W))
  private val kernelX = RegInit(0.U(counterWidth(p.kernel(1)).W))

  private val x = ((outputX * p.strides(1).U).zext +& kernelX.zext) -& BigInt(p.pads(1)).S
  private val y = ((outputY * p.strides(0).U).zext +& kernelY.zext) -& BigInt(p.pads(0)).S
  private val inside = x >= 0.S && x < BigInt(p.shape(2)).S && y >= 0.S && y < BigInt(p.shape(1)).S
  private val readStride = io.inputLayout.map(l => Mux(l.spaced, l.channelStride, (p.shape(1) * p.shape(2)).U)).getOrElse((p.shape(1) * p.shape(2)).U)
  private val address = (channel.zext * readStride.zext +& y * BigInt(p.shape(2)).S) +& x
  private val end = kernelY === (p.kernel(0) - 1).U && kernelX === (p.kernel(1) - 1).U

  io.address := Mux(busy && inside, address.asUInt, 0.U)
  io.valid := busy
  io.padding := busy && !inside
  io.first := busy && kernelY === 0.U && kernelX === 0.U
  io.endGroup := busy && end
  io.last := busy && end && channel === (p.channels - 1).U &&
    outputY === (p.outputHeight - 1).U && outputX === (p.outputWidth - 1).U

  when(io.start) {
    busy := true.B
    channel := 0.U
    outputY := 0.U
    outputX := 0.U
    kernelY := 0.U
    kernelX := 0.U
  }.elsewhen(busy && io.advance) {
    when(kernelX =/= (p.kernel(1) - 1).U) { kernelX := kernelX + 1.U }
      .otherwise {
        kernelX := 0.U
        when(kernelY =/= (p.kernel(0) - 1).U) { kernelY := kernelY + 1.U }
          .otherwise {
            kernelY := 0.U
            when(outputX =/= (p.outputWidth - 1).U) { outputX := outputX + 1.U }
              .otherwise {
                outputX := 0.U
                when(outputY =/= (p.outputHeight - 1).U) { outputY := outputY + 1.U }
                  .otherwise {
                    outputY := 0.U
                    when(channel =/= (p.channels - 1).U) { channel := channel + 1.U }
                      .otherwise { channel := 0.U; busy := false.B }
                  }
              }
          }
      }
  }
}
