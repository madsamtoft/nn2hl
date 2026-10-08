package controller

import chisel3._
import control._
import chiseltest._
import interfaces.TraversalStreamPort
import generator.MemoryHandler
import org.scalatest.flatspec.AnyFlatSpec
import testutil.HandlerHarness

/** Load real RAM and check the shared handler with convolution and pooling descriptors. */
class LayerReadHarness(pattern: AccessPattern, values: Seq[Int], width: Int) extends Module {
  val io = IO(new Bundle {
    val start = Input(Bool())
    val busy = Output(Bool())
    val out = new TraversalStreamPort(1, width)
  })
  val handler = Module(new MemoryHandler(values.length, width, values.length))
  HandlerHarness.defaults(handler)
  val loading = RegInit(true.B)
  val index = RegInit(0.U(math.max(1, chisel3.util.log2Ceil(values.length)).W))
  val memory = VecInit(values.map(_.S(width.W)))
  handler.io.load.active := loading
  handler.io.load.stream.valid := loading
  handler.io.load.stream.bits.data(0) := memory(index)
  handler.io.load.stream.bits.laneValid(0) := true.B
  handler.io.load.stream.bits.last := index === (values.length - 1).U
  when(handler.io.load.stream.fire) {
    when(handler.io.load.stream.bits.last) { loading := false.B }.otherwise { index := index + 1.U }
  }
  val requested = RegInit(false.B)
  when(io.start) { requested := true.B }
  val start = requested && !loading
  when(start) { requested := false.B }
  handler.io.read.start := start
  handler.io.read.request := HandlerHarness.descriptor(pattern, start, handler.io.read.advance, values.length, width)
  io.busy := requested || loading || handler.io.read.busy
  io.out <> handler.io.read.out
}

class LayerMemorySpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "shared handler padding and metadata"

  private def check(pattern: AccessPattern, values: Seq[Int], width: Int,
                    expected: Seq[Int], taps: Int): Unit = {
    test(new LayerReadHarness(pattern, values, width)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.start.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      dut.io.start.poke(true.B)
      dut.clock.step()
      dut.io.start.poke(false.B)
      for ((value, index) <- expected.zipWithIndex) {
        var waited = 0
        while (!dut.io.out.valid.peek().litToBoolean && waited < 20) {
          dut.clock.step()
          waited += 1
        }
        assert(waited < 20, s"Timed out waiting for tap $index")
        dut.io.out.bits.data(0).expect(value.S)
        dut.io.out.bits.laneValid(0).expect(true.B)
        dut.io.out.bits.first.expect((index % taps == 0).B)
        dut.io.out.bits.endGroup.expect((index % taps == taps - 1).B)
        dut.io.out.bits.last.expect((index == expected.size - 1).B)
        // Hold every seventh tap for two cycles under downstream backpressure.
        if (index % 7 == 0) {
          dut.clock.step(2)
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.data(0).expect(value.S)
        }
        dut.io.out.ready.poke(true.B)
        dut.clock.step()
        dut.io.out.ready.poke(false.B)
      }
      dut.io.busy.expect(false.B)
      dut.io.out.valid.expect(false.B)
    }
  }

  it should "preserve zero padding and metadata across convolution stalls" in {
    val p = Window(2, 2, 2, 3, 3, 1, 1)
    val values = (0 until 12).toSeq
    val expected = for {
      oc <- 0 until 2; oy <- 0 until p.outputHeight; ox <- 0 until p.outputWidth
      ic <- 0 until 2; ky <- 0 until 3; kx <- 0 until 3
    } yield {
      val y = oy + ky - 1
      val x = ox + kx - 1
      if (y < 0 || y >= 2 || x < 0 || x >= 3) 0 else values(ic * 6 + y * 3 + x)
    }
    check(p, values, 8, expected, p.taps)
  }

  it should "use the 8-bit pooling minimum even with 32-bit memory storage" in {
    val p = PoolWindow(Seq(1, 2, 2), Seq(2, 2), Seq(1, 1), Seq(1, 1, 1, 1), 8)
    val values = Seq(-9, -3, -7, -5)
    val expected = for {
      oy <- 0 until p.outputHeight; ox <- 0 until p.outputWidth
      ky <- 0 until 2; kx <- 0 until 2
    } yield {
      val y = oy + ky - 1
      val x = ox + kx - 1
      if (y < 0 || y >= 2 || x < 0 || x >= 2) -128 else values(y * 2 + x)
    }
    check(p, values, 32, expected, p.taps)
  }
}
