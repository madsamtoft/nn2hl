package generator

import chisel3._
import chiseltest._
import control.Sequential
import interfaces.{TensorStreamPort, TraversalStreamPort}
import testutil.HandlerHarness
import org.scalatest.flatspec.AnyFlatSpec

class DirectMemoryReadHarness extends Module {
  val io = IO(new Bundle {
    val in = Flipped(new TensorStreamPort(1, 8))
    val start = Input(Bool())
    val clear = Input(Bool())
    val out = new TraversalStreamPort(1, 8)
    val requestAccepted = Output(Bool())
    val requestAddress = Output(UInt(3.W))
    val busy = Output(Bool())
  })
  val handler = Module(new MemoryHandler(8, 8, 8))
  HandlerHarness.defaults(handler)
  handler.io.load.active := true.B
  handler.io.load.stream <> io.in
  handler.io.read.start := io.start
  handler.io.resetTensor := io.clear
  handler.io.read.request := HandlerHarness.descriptor(Sequential(Seq(8)), io.start,
    handler.io.read.advance, 8, 8)
  io.out <> handler.io.read.out
  io.busy := handler.io.read.busy
  io.requestAccepted := handler.io.read.advance
  io.requestAddress := handler.io.read.request.address(0)
}

class DirectMemoryReadSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "direct synchronous memory reading"

  private def load(dut: DirectMemoryReadHarness, offset: Int): Unit = {
    dut.io.start.poke(false.B)
    dut.io.clear.poke(false.B)
    dut.io.in.valid.poke(false.B)
    dut.io.out.ready.poke(false.B)
    dut.clock.step()
    for (i <- 0 until 8) {
      dut.io.in.valid.poke(true.B)
      dut.io.in.bits.data(0).poke((i + offset).S)
      dut.io.in.bits.laneValid(0).poke(true.B)
      dut.io.in.bits.last.poke((i == 7).B)
      dut.io.in.ready.expect(true.B)
      dut.clock.step()
    }
    dut.io.in.valid.poke(false.B)
    dut.io.start.poke(true.B)
    dut.clock.step()
    dut.io.start.poke(false.B)
  }

  private def expectTap(dut: DirectMemoryReadHarness, index: Int, offset: Int): Unit = {
    dut.io.out.valid.expect(true.B)
    dut.io.out.bits.data(0).expect((index + offset).S)
    dut.io.out.bits.laneValid(0).expect(true.B)
    dut.io.out.bits.first.expect((index == 0).B)
    dut.io.out.bits.endGroup.expect((index == 7).B)
    dut.io.out.bits.last.expect((index == 7).B)
  }

  it should "return data one clock after acceptance and sustain one value per clock" in {
    test(new DirectMemoryReadHarness).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      load(dut, 0)
      dut.io.out.ready.poke(true.B)
      dut.io.requestAccepted.expect(true.B)
      dut.io.requestAddress.expect(0.U)
      dut.io.out.valid.expect(false.B)
      dut.clock.step()
      for (i <- 0 until 8) {
        expectTap(dut, i, 0)
        dut.io.requestAccepted.expect((i < 7).B)
        if (i < 7) dut.io.requestAddress.expect((i + 1).U)
        dut.clock.step()
      }
      dut.io.busy.expect(false.B)
      dut.io.out.valid.expect(false.B)
      dut.io.requestAccepted.expect(false.B)
    }
  }

  it should "hold first middle and final responses during stalls and restart cleanly" in {
    test(new DirectMemoryReadHarness).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      for (run <- 0 until 2) {
        load(dut, run * 10)
        dut.io.out.ready.poke(false.B)
        // One prefetch is allowed while the consumer is not ready.
        dut.io.requestAccepted.expect(true.B)
        dut.clock.step()
        for (i <- 0 until 8) {
          var waited = 0
          while (!dut.io.out.valid.peek().litToBoolean && waited < 10) {
            dut.clock.step()
            waited += 1
          }
          assert(waited < 10, s"Timed out at tap $i")
          expectTap(dut, i, run * 10)
          if (Set(0, 3, 7).contains(i)) {
            dut.io.out.ready.poke(false.B)
            for (_ <- 0 until 4) {
              dut.io.requestAccepted.expect(false.B)
              dut.clock.step()
              expectTap(dut, i, run * 10)
            }
          }
          dut.io.out.ready.poke(true.B)
          dut.clock.step()
        }
        dut.io.busy.expect(false.B)
        dut.io.out.valid.expect(false.B)
        dut.io.clear.poke(true.B)
        dut.clock.step()
        dut.io.clear.poke(false.B)
      }
    }
  }
}
