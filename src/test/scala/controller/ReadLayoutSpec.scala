package controller

import chisel3._
import control._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import testutil.WindowConfigPokes

class ReadLayoutSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "controller-owned physical channel addresses"
  private def layout(l: ReadLayout, spaced: Boolean): Unit = {
    l.spaced.poke(spaced.B)
    l.channelElements.poke(9.U)
    l.channelStride.poke(16.U)
  }
  it should "read both convolution input channels with the selected physical stride" in {
    val p = Window(2, 1, 3, 3, 2, 1, 0)
    test(new WindowControl(WindowLimits(Seq(p)), 32, 8)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.output.advance.poke(false.B)
      for (spaced <- Seq(true, false)) {
        WindowConfigPokes.poke(dut.io.config, p, if (spaced) 16 else 9)
        dut.io.traversal.advance.poke(false.B); dut.io.traversal.start.poke(true.B); dut.clock.step()
        dut.io.traversal.start.poke(false.B)
        for (oy <- 0 until 2; ox <- 0 until 2; ic <- 0 until 2; ky <- 0 until 2; kx <- 0 until 2) {
          dut.io.traversal.request.address(0).expect((ic * (if (spaced) 16 else 9) + (oy + ky) * 3 + ox + kx).U)
          dut.io.traversal.advance.poke(true.B); dut.clock.step()
        }
        dut.io.traversal.request.laneValid(0).expect(false.B)
      }
    }
  }
  it should "read pooling channels using the stage-selected physical stride" in {
    val p = PoolWindow(Seq(2,3,3), Seq(2,2), Seq(1,1), Seq(0,0,0,0), 8)
    test(new PoolControl(p, 32, 8, Some(16))).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.advance.poke(false.B); dut.io.start.poke(true.B); dut.clock.step()
      dut.io.start.poke(false.B)
      for (ic <- 0 until 2; oy <- 0 until 2; ox <- 0 until 2; ky <- 0 until 2; kx <- 0 until 2) {
        dut.io.request.address(0).expect((ic * 16 + (oy + ky) * 3 + ox + kx).U)
        dut.io.advance.poke(true.B); dut.clock.step()
      }
      dut.io.request.laneValid(0).expect(false.B)
    }
  }
  it should "skip gaps on repeated sequential reads and keep addresses stable during stalls" in {
    test(new SequentialTraversal(Sequential(Seq(2,3,3), broadcastOutputs = Some(2)), 1, 32, 8, physicalLayout = true)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      for (spaced <- Seq(true, false)) {
        layout(dut.io.inputLayout.get, spaced)
        dut.io.advance.poke(false.B); dut.io.start.poke(true.B); dut.clock.step()
        dut.io.start.poke(false.B)
        for (pass <- 0 until 2; i <- 0 until 18) {
          val address = (if (spaced) (i / 9) * 16 + i % 9 else i).U
          dut.io.request.address(0).expect(address)
          dut.io.advance.poke(false.B); dut.clock.step(2)
          dut.io.request.address(0).expect(address)
          dut.io.request.last.expect((pass == 1 && i == 17).B)
          dut.io.advance.poke(true.B); dut.clock.step()
        }
      }
    }
  }

  it should "use the planned channel stride without a runtime layout divider" in {
    test(new SequentialTraversal(Sequential(Seq(3,3,3), broadcastOutputs = Some(2)),
      1, 64, 8, staticChannelStride = Some(16))).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.advance.poke(false.B); dut.io.start.poke(true.B); dut.clock.step()
      dut.io.start.poke(false.B)
      for (pass <- 0 until 2; i <- 0 until 27) {
        dut.io.request.address(0).expect(((i / 9) * 16 + i % 9).U)
        dut.io.request.last.expect((pass == 1 && i == 26).B)
        dut.io.advance.poke(true.B); dut.clock.step()
      }
    }
  }

  it should "increment flattened non-power-of-two blocks through stalls, sweeps and restart" in {
    test(new SequentialTraversal(Sequential(Seq(18), broadcastOutputs = Some(3)), 1, 32, 8,
      staticLayout = StorageLayout.ChannelSpaced(9, 16)))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        for (_ <- 0 until 2) {
          dut.io.advance.poke(false.B); dut.io.start.poke(true.B); dut.clock.step()
          dut.io.start.poke(false.B)
          for (row <- 0 until 3; i <- 0 until 18) {
            val address = (i / 9) * 16 + i % 9
            for (_ <- 0 until 3) {
              dut.io.request.address(0).expect(address.U)
              dut.io.request.first.expect((i == 0).B)
              dut.io.request.endGroup.expect((i == 17).B)
              dut.io.request.last.expect((i == 17 && row == 2).B)
              dut.io.advance.poke(false.B); dut.clock.step()
            }
            dut.io.advance.poke(true.B); dut.clock.step()
          }
          dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
        }
      }
  }
}
