package generator

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class SkipMemorySpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "scalar Skip memory transactions"

  for (skipOnly <- Seq(false, true)) {
    it should s"hold paired operands under stalls and preserve ownership for Skip-only=$skipOnly" in {
      test(new MemoryHandler(8, 8, 4, Some(8)))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.io.load.active.poke(false.B)
        dut.io.load.stream.valid.poke(false.B)
        dut.io.write.stream.valid.poke(false.B)
        dut.io.writeConfig.start.poke(false.B)
        dut.io.writeConfig.length.poke(4.U)
        dut.io.writeConfig.addressed.poke(false.B)
        dut.io.read.start.poke(false.B)
        dut.io.read.out.ready.poke(false.B)
        dut.io.saveToSkip.poke(false.B)
        dut.io.skipOnly.poke(false.B)
        dut.io.readSkip.poke(false.B)
        dut.io.skipReadAddress.valid.poke(true.B)
        dut.io.skipReadAddress.bits.poke(0.U)
        dut.io.write.address.poke(0.U)
        dut.io.read.request.address(0).poke(0.U)
        dut.io.read.request.enable(0).poke(true.B)
        dut.io.read.request.laneValid(0).poke(true.B)
        dut.io.read.request.first.poke(false.B)
        dut.io.read.request.endGroup.poke(false.B)
        dut.io.read.request.last.poke(false.B)
        dut.io.read.request.paddingValue.poke(0.S)
        for (_ <- 0 until 2) {
          dut.io.resetTensor.poke(true.B)
          dut.clock.step()
          dut.io.resetTensor.poke(false.B)
          dut.io.load.active.poke(true.B)
          for (i <- 0 until 4) {
            dut.io.load.stream.valid.poke(true.B)
            dut.io.load.stream.bits.data(0).poke((i + 1).S)
            dut.io.load.stream.bits.laneValid(0).poke(true.B)
            dut.io.load.stream.bits.last.poke((i == 3).B)
            dut.io.load.stream.ready.expect(true.B)
            dut.clock.step()
          }
          dut.io.load.stream.valid.poke(false.B)
          dut.io.load.active.poke(false.B)
          def write(values: Seq[Int], save: Boolean, only: Boolean, addressed: Boolean): Unit = {
            dut.io.saveToSkip.poke(save.B)
            dut.io.skipOnly.poke(only.B)
            dut.io.writeConfig.addressed.poke(addressed.B)
            dut.io.writeConfig.start.poke(true.B)
            dut.clock.step()
            dut.io.writeConfig.start.poke(false.B)
            for ((value, i) <- values.zipWithIndex) {
              dut.io.write.stream.valid.poke(true.B)
              dut.io.write.stream.bits.data(0).poke(value.S)
              dut.io.write.stream.bits.laneValid(0).poke(true.B)
              dut.io.write.stream.bits.last.poke((i == 3).B)
              dut.io.write.address.poke((if (addressed) Seq(0, 1, 4, 5)(i) else i).U)
              dut.io.write.stream.ready.expect(true.B)
              dut.io.write.completed.expect((i == 3).B)
              dut.clock.step()
            }
            dut.io.write.stream.valid.poke(false.B)
          }
          val skip = Seq(10, 20, 30, 40)
          if (skipOnly) {
            // Leave the inactive destination full: Skip-only readiness must not
            // depend on clearing or accepting a write into either A/B bank.
            write(Seq(99, 98, 97, 96), save = false, only = false, addressed = false)
            write(Seq(1, 2, 3, 4), save = false, only = false, addressed = false)
          }
          write(skip, save = true, only = skipOnly, addressed = true)
          dut.io.status.sourceIsB.expect((!skipOnly).B)
          val primary = if (skipOnly) Seq(1, 2, 3, 4) else Seq(5, 6, 7, 8)
          if (!skipOnly) write(primary, save = false, only = false, addressed = false)
          dut.io.status.sourceIsB.expect(false.B)
          dut.io.readSkip.poke(true.B)
          dut.io.read.start.poke(true.B)
          dut.clock.step()
          dut.io.read.start.poke(false.B)
          var requested = 0
          var received = 0
          var cycles = 0
          var stalled: Option[(BigInt, BigInt, Boolean)] = None
          while (received < 4 && cycles < 100) {
            val i = requested min 3
            dut.io.read.request.address(0).poke(i.U)
            dut.io.skipReadAddress.bits.poke(Seq(0, 1, 4, 5)(i).U)
            dut.io.read.request.last.poke((i == 3).B)
            val ready = cycles % 4 == 0
            dut.io.read.out.ready.poke(ready.B)
            if (dut.io.read.advance.peek().litToBoolean) requested += 1
            if (dut.io.read.out.valid.peek().litToBoolean) {
              val packet = (dut.io.read.out.bits.data(0).peek().litValue, dut.io.skipData.peek().litValue,
                dut.io.read.out.bits.last.peek().litToBoolean)
              assert(packet == ((BigInt(primary(received)), BigInt(skip(received)), received == 3)))
              stalled.foreach(previous => assert(packet == previous))
              stalled = if (ready) None else Some(packet)
              if (ready) received += 1
            } else assert(stalled.isEmpty)
            dut.clock.step()
            cycles += 1
          }
          assert(requested == 4 && received == 4)
          dut.io.read.out.ready.poke(false.B)
        }
      }
    }
  }
}
