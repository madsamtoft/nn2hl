package controller

import chisel3._
import chiseltest._
import control._
import org.scalatest.flatspec.AnyFlatSpec

class PoolLaneHarness(p: PoolWindow, lanes: Int, capacity: Int, storage: StorageLayout) extends Module {
  val io = IO(Vec(lanes, new TraversalIO(1, capacity, 8)))
  for (l <- 0 until lanes) {
    val lane = Module(new LaneTraversal(p, p.outputs, l, lanes, capacity, 8, storage))
    lane.io.start := io(l).start
    lane.io.advance := io(l).advance
    io(l).request := lane.io.request
  }
}

class LaneTraversalSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "independent output-window assignment"
  it should "step across rectangular convolution rows and channels with a spaced input" in {
    val p = Window(2, 3, 8, 6, 3, 2, 1, 2, 1, 0)
    val channelStride = 53
    val lanes = 4
    val lane = 2
    test(new ConvLaneTraversal(p, lane, lanes, p.inChannels * channelStride, 8,
      StorageLayout.ChannelSpaced(p.height * p.width, channelStride))) { dut =>
      dut.io.start.poke(true.B)
      dut.io.advance.poke(false.B)
      dut.clock.step()
      dut.io.start.poke(false.B)
      for (out <- lane until p.outputs by lanes; ic <- 0 until p.inChannels;
           ky <- 0 until p.kernelHeight; kx <- 0 until p.kernelWidth) {
        val x = out % p.outputWidth * p.strideX + kx - p.padX
        val y = out / p.outputWidth % p.outputHeight * p.strideY + ky - p.padY
        val inside = x >= 0 && x < p.width && y >= 0 && y < p.height
        val end = ic == p.inChannels - 1 && ky == p.kernelHeight - 1 && kx == p.kernelWidth - 1
        dut.io.request.laneValid(0).expect(true.B)
        dut.io.request.enable(0).expect(inside.B)
        dut.io.request.address(0).expect((if (inside) ic * channelStride + y * p.width + x else 0).U)
        dut.io.request.first.expect((ic == 0 && ky == 0 && kx == 0).B)
        dut.io.request.endGroup.expect(end.B)
        dut.io.request.last.expect((end && out + lanes >= p.outputs).B)
        dut.io.advance.poke(true.B)
        dut.clock.step()
      }
      dut.io.request.laneValid(0).expect(false.B)
    }
  }

  private val cases = Seq(
    ("spaced rectangular overlap", PoolWindow(Seq(3, 4, 5), Seq(3, 2), Seq(1, 1), Seq(1, 2, 0, 1), 8), 32),
    ("large strides", PoolWindow(Seq(2, 5, 7), Seq(2, 3), Seq(3, 4), Seq(0, 0, 1, 2), 8), 35),
    ("empty assignments", PoolWindow(Seq(1, 1, 1), Seq(1, 1), Seq(1, 1), Seq(0, 0, 0, 0), 8), 1),
    ("entirely padded windows", PoolWindow(Seq(2, 2, 3), Seq(1, 2), Seq(2, 1), Seq(3, 4, 2, 3), 8), 9))
  for (lanes <- Seq(1, 2, 4, 8); (name, p, stride) <- cases) {
    it should s"preserve addresses and lane-local boundaries for $name at P=$lanes" in {
      val capacity = p.channels * stride
      val storage = if (stride == p.shape.tail.product) StorageLayout.Packed
        else StorageLayout.ChannelSpaced(p.shape.tail.product, stride)
      test(new PoolLaneHarness(p, lanes, capacity, storage)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        val indices = (0 until lanes).map(l => (l until p.outputs by lanes).toVector)
        for (l <- 0 until lanes) { dut.io(l).start.poke(false.B); dut.io(l).advance.poke(false.B) }
        dut.clock.step()
        for (run <- 0 until 2) {
          for (l <- 0 until lanes) dut.io(l).start.poke(true.B)
          dut.clock.step()
          for (l <- 0 until lanes) dut.io(l).start.poke(false.B)
          val accepted = Array.fill(lanes)(0)
          var ticks = 0
          while (accepted.indices.exists(l => accepted(l) < indices(l).size * p.taps)) {
            assert(ticks < p.outputs * p.taps * 4 + 20)
            for (l <- 0 until lanes) {
              val port = dut.io(l)
              val done = accepted(l) == indices(l).size * p.taps
              port.request.laneValid(0).expect((!done).B)
              if (!done) {
                val out = indices(l)(accepted(l) / p.taps)
                val tap = accepted(l) % p.taps
                val c = out / (p.outputWidth * p.outputHeight)
                val y = out / p.outputWidth % p.outputHeight * p.strides(0) + tap / p.kernel(1) - p.pads(0)
                val x = out % p.outputWidth * p.strides(1) + tap % p.kernel(1) - p.pads(1)
                val enabled = y >= 0 && y < p.shape(1) && x >= 0 && x < p.shape(2)
                port.request.enable(0).expect(enabled.B)
                port.request.address(0).expect((if (enabled) c * stride + y * p.shape(2) + x else 0).U)
                port.request.paddingValue.expect((-128).S)
                port.request.first.expect((tap == 0).B)
                port.request.endGroup.expect((tap == p.taps - 1).B)
                port.request.last.expect((accepted(l) == indices(l).size * p.taps - 1).B)
              }
              val advance = !done && (ticks + l + run) % 5 != 2
              port.advance.poke(advance.B)
              if (advance) accepted(l) += 1
            }
            dut.clock.step(); ticks += 1
          }
          for (l <- 0 until lanes) dut.io(l).request.laneValid(0).expect(false.B)
          dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
        }
      }
    }
  }
}
