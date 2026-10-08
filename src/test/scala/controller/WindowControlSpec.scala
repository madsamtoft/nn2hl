package controller

import chisel3._
import control._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import operators.MemoryHarness._

/** A combinational, read-only vector containing values 0 through 63. */
class WindowMemoryHarness extends Module {
  val io = IO(new Bundle {
    val start = Input(Bool())
    val advance = Input(Bool())
    val address = Output(UInt(6.W))
    val data = Output(UInt(8.W))
    val valid = Output(Bool())
    val padding = Output(Bool())
    val first = Output(Bool())
    val endGroup = Output(Bool())
    val last = Output(Bool())
  })

  val pattern = Window(1, 1, 8, 8, 3, 1, 0)
  val controller = Module(new WindowControl(WindowLimits(Seq(pattern)), capacity = 64, dataWidth = 8))
  WindowConfig.assign(controller.io.config, pattern)
  val memory = VecInit((0 until 64).map(_.U(8.W)))
  controller.io.traversal.start := io.start
  controller.io.traversal.advance := io.advance
  controller.io.output.advance := false.B
  io.address := controller.io.traversal.request.address(0)
  io.valid := controller.io.traversal.request.laneValid(0)
  io.padding := !controller.io.traversal.request.enable(0)
  io.first := controller.io.traversal.request.first
  io.endGroup := controller.io.traversal.request.endGroup
  io.last := controller.io.traversal.request.last
  io.data := Mux(io.valid && !io.padding, memory(io.address), 0.U)
}

class WindowControlSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "WindowControl"

  it should "read every 3x3 window of an 8x8 memory in convolution order" in {
    test(new WindowMemoryHarness).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.io.start.poke(false.B)
      dut.io.advance.poke(false.B)
      dut.io.valid.expect(false.B)
      dut.clock.step()

      dut.io.start.poke(true.B)
      dut.clock.step()
      dut.io.start.poke(false.B)

      for (oy <- 0 until 6; ox <- 0 until 6;
           ky <- 0 until 3; kx <- 0 until 3) {
        val expectedAddress = (oy + ky) * 8 + ox + kx
        dut.io.valid.expect(true.B)
        dut.io.padding.expect(false.B)
        dut.io.address.expect(expectedAddress.U)
        dut.io.data.expect(expectedAddress.U)
        dut.io.first.expect((ky == 0 && kx == 0).B)
        dut.io.endGroup.expect((ky == 2 && kx == 2).B)
        dut.io.last.expect((oy == 5 && ox == 5 && ky == 2 && kx == 2).B)

        // With no advance, the current tap must remain unchanged.
        if (oy == 0 && ox == 0 && ky == 0 && kx == 0) {
          dut.io.advance.poke(false.B)
          dut.clock.step(2)
          dut.io.address.expect(0.U)
          dut.io.valid.expect(true.B)
        }
        dut.io.advance.poke(true.B)
        dut.clock.step()
      }

      dut.io.advance.poke(false.B)
      dut.io.valid.expect(false.B)
      dut.io.last.expect(false.B)
      dut.clock.step(2)

      // A new start must begin again at address zero.
      dut.io.start.poke(true.B)
      dut.clock.step()
      dut.io.start.poke(false.B)
      dut.io.valid.expect(true.B)
      dut.io.address.expect(0.U)
      dut.io.first.expect(true.B)
    }
  }
}
