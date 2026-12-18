package generator

import chisel3._
import chiseltest._
import config.Verification
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable

class StageWriteDeliverySpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "registered stage write delivery"

  private def drive(dut: StageWriteDelivery, n: Int): Unit = {
    dut.io.in.valid.poke(true.B)
    dut.io.in.bits.primary.poke((n % 3 != 1).B)
    dut.io.in.bits.skip.poke((n % 3 != 0).B)
    dut.io.in.bits.write.last.poke((n % 7 == 6).B)
    for (l <- 0 until 4) {
      dut.io.in.bits.write.data(l).poke((n * 4 + l - 64).S)
      dut.io.in.bits.write.address(l).poke(((n * 4 + l) % 128).U)
      dut.io.in.bits.write.enable(l).poke((l != n % 4).B)
    }
  }

  it should "retain complete ordered packets through independent destination stalls and partial-mirror reset" in {
    test(Verification.withEnabled(true) { new StageWriteDelivery(128, 4, 16, groupSize = 2) }) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.primary.ready.poke(false.B); dut.io.skip.ready.poke(false.B)
      dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
      // Accept one mirrored half, then cancel while the other half is stalled.
      drive(dut, 2); dut.clock.step(); dut.io.in.valid.poke(false.B)
      dut.io.primary.ready.poke(true.B); dut.clock.step()
      dut.io.primary.valid.expect(false.B); dut.io.skip.valid.expect(true.B)
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
      dut.io.busy.expect(false.B)

      val primary = mutable.Queue.empty[Int]
      val skip = mutable.Queue.empty[Int]
      var sent = 0; var cycle = 0
      def check(port: interfaces.StreamPort[memory.BankedWriteRequest], n: Int): Unit = {
        port.bits.last.expect((n % 7 == 6).B)
        for (l <- 0 until 4) {
          port.bits.data(l).expect((n * 4 + l - 64).S)
          port.bits.address(l).expect(((n * 4 + l) % 128).U)
          port.bits.enable(l).expect((l != n % 4).B)
        }
      }
      while (sent < 80 || primary.nonEmpty || skip.nonEmpty || dut.io.busy.peek().litToBoolean) {
        assert(cycle < 1200, "Delivery failed to drain")
        if (sent < 80) drive(dut, sent) else dut.io.in.valid.poke(false.B)
        // Readiness on either destination must not affect upstream admission.
        dut.io.primary.ready.poke(false.B); dut.io.skip.ready.poke(false.B)
        val admission = dut.io.in.ready.peek().litToBoolean
        dut.io.primary.ready.poke((cycle % 7 >= 3).B)
        dut.io.skip.ready.poke((cycle % 11 >= 5).B)
        dut.io.in.ready.expect(admission.B)
        if (sent < 80 && admission) {
          if (sent % 3 != 1) primary.enqueue(sent)
          if (sent % 3 != 0) skip.enqueue(sent)
          sent += 1
        }
        for ((port, expected) <- Seq(dut.io.primary -> primary, dut.io.skip -> skip)) {
          if (port.valid.peek().litToBoolean) {
            assert(expected.nonEmpty, "Unreserved or duplicated packet")
            check(port, expected.front)
            if (port.ready.peek().litToBoolean) expected.dequeue()
          }
        }
        dut.clock.step(); cycle += 1
      }
    }
  }

  it should "sustain one complete transaction per clock after one cycle of fill" in {
    test(Verification.withEnabled(true) { new StageWriteDelivery(128, 4, 16) }) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.primary.ready.poke(true.B); dut.io.skip.ready.poke(true.B)
      dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
      for (n <- 0 until 40) {
        drive(dut, n)
        dut.io.in.ready.expect(true.B)
        if (n == 0) { dut.io.primary.valid.expect(false.B); dut.io.skip.valid.expect(false.B) }
        else {
          dut.io.primary.valid.expect(((n - 1) % 3 != 1).B)
          dut.io.skip.valid.expect(((n - 1) % 3 != 0).B)
        }
        dut.clock.step()
      }
      dut.io.in.valid.poke(false.B); dut.clock.step()
      dut.io.busy.expect(false.B)
    }
  }

  it should "delay grouped reset release and start together and cancel an outstanding start" in {
    class Harness extends Module {
      val io = IO(new Bundle {
        val clear = Input(Bool())
        val start = Input(Bool())
        val localReset = Output(Vec(17, Bool()))
        val localStart = Output(Vec(17, Bool()))
      })
      val controls = withReset(reset.asBool || io.clear) {
        LaneControlDistribution(0 until 17, 32, true, io.start)
      }
      for (l <- 0 until 17) {
        io.localReset(l) := controls(l).reset
        io.localStart(l) := controls(l).start
      }
    }
    test(new Harness) { dut =>
      dut.io.clear.poke(true.B); dut.io.start.poke(false.B); dut.clock.step(2)
      dut.io.localReset.foreach(_.expect(true.B))
      dut.io.clear.poke(false.B); dut.io.start.poke(true.B)
      dut.io.localReset.foreach(_.expect(true.B)); dut.io.localStart.foreach(_.expect(false.B))
      dut.clock.step(); dut.io.start.poke(false.B)
      dut.io.localReset.foreach(_.expect(false.B)); dut.io.localStart.foreach(_.expect(true.B))
      dut.io.clear.poke(true.B); dut.clock.step()
      dut.io.localReset.foreach(_.expect(true.B)); dut.io.localStart.foreach(_.expect(false.B))
      dut.io.clear.poke(false.B); dut.clock.step()
      dut.io.localReset.foreach(_.expect(false.B)); dut.io.localStart.foreach(_.expect(false.B))
    }
    val rtl = (new chisel3.stage.ChiselStage).emitVerilog(new Harness,
      Array("--target-dir", "build/architectural-pipeline-control-structure"))
    assert("dont_touch = \"yes\"".r.findAllIn(rtl).size == 6,
      "Each of three occupied lane groups needs preserved reset-release and start roots")
    assert(!rtl.contains("laneGroupActive_3"), "Empty lane groups must not instantiate controls")
  }
}
