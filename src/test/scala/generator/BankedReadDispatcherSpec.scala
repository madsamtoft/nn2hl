package generator

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable
import chisel3.util._
import config.{Profiling, Verification}
import control.TraversalRequest
import interfaces._
import memory._

class BankedLaneDeliveryHarness(p: Int) extends Module {
  val fabric = Module(Profiling.withEnabled(true) { new BankedActivationMemory(17, p, 8, 4) })
  val dispatcher = Module(new BankedReadDispatcher(17, p, 8, readReservations = fabric.slots))
  val io = IO(new Bundle {
    val configure = Input(Bool())
    val configureReady = Output(Bool())
    val write = Flipped(new StreamPort(new BankedWriteRequest(17, p, 8)))
    val full = Output(Bool())
    val requests = Input(Vec(p, new TraversalRequest(1, 17, 8)))
    val advance = Output(Vec(p, Bool()))
    val operands = Vec(p, new TraversalStreamPort(1, 8))
    val physicalReads = Output(UInt(log2Ceil(p + 1).W))
    val busy = Output(Bool())
  })
  fabric.io.restart := false.B
  fabric.io.configure.valid := io.configure
  fabric.io.configure.bits.load := true.B
  fabric.io.configure.bits.length := 17.U
  io.configureReady := fabric.io.configure.ready
  fabric.io.write <> io.write
  io.full := fabric.io.sourceFull
  fabric.io.read <> dispatcher.io.read
  dispatcher.io.response <> fabric.io.response
  dispatcher.io.requests := io.requests
  io.advance := dispatcher.io.advance
  io.operands <> dispatcher.io.operands
  io.physicalReads := fabric.traffic.get.reads
  io.busy := dispatcher.io.busy || fabric.io.readBusy
}

class BankedReadDispatcherSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "reserved independent lane delivery"
  for (p <- Seq(1, 2, 4, 8)) {
    it should s"hold a stalled lane without blocking other lanes or changing accepted metadata at P=$p" in {
      test(new BankedReadDispatcher(17, p, 8, readReservations = 4, depth = 4)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        val assigned = Array.fill(p)(0)
        val consumed = Array.fill(p)(0)
        case class Reply(values: Vector[Int], mask: Vector[Boolean], due: Int)
        val responses = mutable.Queue.empty[Reply]
        var ticks = 0
        var otherProgress = false
        var saturation = false
        var retireRefill = 0
        val trace = java.security.MessageDigest.getInstance("SHA-256")
        while (consumed.exists(_ < 25) && ticks < 2000) {
          for (l <- 0 until p) {
            val n = assigned(l)
            val r = dut.io.requests(l)
            r.address(0).poke(((n * 3 + l) % 17).U)
            r.enable(0).poke((n % 5 != 0).B)
            r.laneValid(0).poke((n < 25).B)
            r.paddingValue.poke((-100 - l).S)
            r.first.poke((n % 3 == 0).B)
            r.endGroup.poke((n % 3 == 2 || n == 24).B)
            r.last.poke((n == 24).B)
            dut.io.operands(l).ready.poke((if (l == 0) ticks >= 70 && ticks % 7 >= 3 else ticks % 9 != 2).B)
          }
          dut.io.read.ready.poke((responses.size < 4 && ticks % 5 != 1).B)
          val returning = responses.headOption.filter(_.due <= ticks)
          dut.io.response.valid.poke(returning.nonEmpty.B)
          dut.io.response.bits.tag.poke(0.U)
          for (l <- 0 until p) {
            dut.io.response.bits.laneValid(l).poke(returning.exists(_.mask(l)).B)
            dut.io.response.bits.data(l).poke(returning.map(_.values(l)).getOrElse(0).S)
          }
          val returnFire = returning.nonEmpty && dut.io.response.ready.peek().litToBoolean
          val readFire = dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean
          if (readFire && returnFire) retireRefill += 1
          val events = Vector.tabulate(p) { l =>
            val out = dut.io.operands(l)
            val take = out.valid.peek().litToBoolean && out.ready.peek().litToBoolean
            s"${dut.io.advance(l).peek().litToBoolean}:${dut.io.reserved(l).peek().litValue}:$take:" +
              (if (take) s"${out.bits.data(0).peek().litValue}:${out.bits.first.peek().litToBoolean}:${out.bits.endGroup.peek().litToBoolean}:${out.bits.last.peek().litToBoolean}" else "-")
          }
          trace.update(s"$ticks:$readFire:$returnFire:${events.mkString("|")}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))
          if (dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
            val mask = dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
            val values = Vector.tabulate(p) { l =>
              if (dut.io.read.bits.enable(l).peek().litToBoolean)
                dut.io.read.bits.address(l).peek().litValue.toInt * 5 - 40
              else dut.io.read.bits.padding(l).peek().litValue.toInt
            }
            responses.enqueue(Reply(values, mask, ticks + 2 + ticks % 3))
          }
          for (l <- 0 until p) {
            if (dut.io.advance(l).peek().litToBoolean) assigned(l) += 1
            assert(dut.io.reserved(l).peek().litValue <= 4)
            if (ticks < 70 && l == 0 && dut.io.reserved(l).peek().litValue == 4) saturation = true
            val port = dut.io.operands(l)
            if (port.valid.peek().litToBoolean) {
              val n = consumed(l)
              port.bits.data(0).expect((if (n % 5 == 0) -100 - l else ((n * 3 + l) % 17) * 5 - 40).S)
              port.bits.first.expect((n % 3 == 0).B)
              port.bits.endGroup.expect((n % 3 == 2 || n == 24).B)
              port.bits.last.expect((n == 24).B)
              port.bits.laneValid(0).expect(true.B)
              if (port.ready.peek().litToBoolean) consumed(l) += 1
            }
          }
          if (p > 1 && ticks < 70 && consumed(1) > 4 && consumed(0) == 0) otherProgress = true
          if (returnFire) responses.dequeue()
          dut.clock.step(); ticks += 1
        }
        assert(assigned.forall(_ == 25) && consumed.forall(_ == 25) && saturation)
        assert(retireRefill > 0, "The stress must exercise simultaneous metadata retirement/refill")
        if (p > 1) assert(otherProgress, "A held lane blocked independent consumers")
        dut.io.busy.expect(false.B)
        info(s"P=$p delivered ${consumed.toVector} in $ticks clocks; independent_progress=$otherProgress")
        info(s"DISPATCHTRACE P=$p sha256=${trace.digest().map(b => f"${b & 255}%02x").mkString}")
        info(s"P=$p simultaneous_retire_refill=$retireRefill")
      }
    }
  }

  for (p <- Seq(2, 4, 8)) {
    it should s"isolate request reservation from fabric ready and cancel queued work on reset at P=$p" in {
      test(new BankedReadDispatcher(17, p, 8, readReservations = 4, depth = 8))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          def request(address: Int, valid: Boolean): Unit = {
            for (l <- 0 until p) {
              val r = dut.io.requests(l)
              r.address(0).poke(address.U); r.enable(0).poke(true.B)
              r.laneValid(0).poke(valid.B); r.paddingValue.poke(0.S)
              r.first.poke(true.B); r.endGroup.poke(true.B); r.last.poke(true.B)
              dut.io.operands(l).ready.poke(false.B)
            }
          }
          dut.io.response.valid.poke(false.B); dut.io.response.bits.tag.poke(0.U)
          for (l <- 0 until p) {
            dut.io.response.bits.laneValid(l).poke(true.B)
            dut.io.response.bits.data(l).poke((l - 10).S)
          }
          dut.io.read.ready.poke(false.B)
          for (address <- 0 until 2) {
            request(address, true)
            dut.io.advance.foreach(_.expect(true.B))
            dut.clock.step()
          }
          request(2, true)
          dut.io.advance.foreach(_.expect(false.B))
          dut.io.read.bits.address.foreach(_.expect(0.U))
          // A full queue stays unavailable combinationally even when its head
          // can retire. This is the timing boundary, not a fall-through slot.
          dut.io.read.ready.poke(true.B)
          dut.io.advance.foreach(_.expect(false.B))
          dut.clock.step()
          dut.io.read.bits.address.foreach(_.expect(1.U))
          dut.io.advance.foreach(_.expect(true.B))
          dut.clock.step() // simultaneous dequeue and enqueue, without a bubble
          request(0, false)
          dut.io.read.bits.address.foreach(_.expect(2.U))
          dut.io.read.ready.poke(false.B)
          dut.io.busy.expect(true.B)
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.read.valid.expect(false.B); dut.io.busy.expect(false.B)
          dut.io.reserved.foreach(_.expect(0.U))
          request(9, true); dut.clock.step(); request(0, false)
          dut.io.read.bits.address.foreach(_.expect(9.U))
          dut.io.read.ready.poke(true.B); dut.io.read.valid.expect(true.B)
          dut.clock.step()
          dut.io.response.valid.poke(true.B); dut.clock.step()
          dut.io.response.valid.poke(false.B)
          for (l <- 0 until p) {
            val out = dut.io.operands(l)
            out.valid.expect(true.B); out.bits.data(0).expect((l - 10).S)
            out.bits.first.expect(true.B); out.bits.endGroup.expect(true.B)
            out.bits.last.expect(true.B); out.ready.poke(true.B)
          }
          dut.clock.step(); dut.io.busy.expect(false.B)
        }
    }
  }

  for (p <- Seq(2, 4, 8)) {
    it should s"broadcast one physical read into independently stalled scalar operand queues at P=$p" in {
      test(Verification.withEnabled(true) { new BankedLaneDeliveryHarness(p) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          dut.io.configure.poke(true.B); dut.io.write.valid.poke(false.B)
          for (l <- 0 until p) {
            val r = dut.io.requests(l)
            r.address(0).poke(0.U); r.enable(0).poke(true.B); r.laneValid(0).poke(false.B)
            r.paddingValue.poke(0.S); r.first.poke(false.B); r.endGroup.poke(true.B); r.last.poke(false.B)
            dut.io.operands(l).ready.poke(false.B)
          }
          dut.clock.step(); dut.io.configure.poke(false.B)
          for (base <- 0 until 17 by p) {
            dut.io.write.valid.poke(true.B); dut.io.write.bits.last.poke((base + p >= 17).B)
            for (l <- 0 until p) {
              dut.io.write.bits.enable(l).poke((base + l < 17).B)
              dut.io.write.bits.address(l).poke((base + l).U)
              dut.io.write.bits.data(l).poke((base + l - 23).S)
            }
            var wait = 0
            while (!dut.io.write.ready.peek().litToBoolean && wait < 100) { dut.clock.step(); wait += 1 }
            assert(wait < 100); dut.clock.step()
          }
          dut.io.write.valid.poke(false.B)
          var wait = 0
          while (!dut.io.full.peek().litToBoolean && wait < 100) { dut.clock.step(); wait += 1 }
          assert(wait < 100)
          val assigned = Array.fill(p)(0); val consumed = Array.fill(p)(0)
          var ticks = 0; var reads = 0; var independent = false
          while (consumed.exists(_ < 9) && ticks < 500) {
            for (l <- 0 until p) {
              dut.io.requests(l).laneValid(0).poke((assigned(l) < 9).B)
              dut.io.requests(l).first.poke((assigned(l) == 0).B)
              dut.io.requests(l).last.poke((assigned(l) == 8).B)
              dut.io.operands(l).ready.poke((l != 0 || ticks >= 60).B)
              if (dut.io.advance(l).peek().litToBoolean) assigned(l) += 1
              val out = dut.io.operands(l)
              if (out.valid.peek().litToBoolean) {
                out.bits.data(0).expect((-23).S)
                out.bits.first.expect((consumed(l) == 0).B)
                out.bits.last.expect((consumed(l) == 8).B)
                if (out.ready.peek().litToBoolean) consumed(l) += 1
              }
            }
            if (ticks < 60 && consumed(0) == 0 && consumed(1) == 9) independent = true
            reads += dut.io.physicalReads.peek().litValue.toInt
            dut.clock.step(); ticks += 1
          }
          assert(consumed.forall(_ == 9) && independent && reads < 9 * p)
          dut.io.busy.expect(false.B)
          info(s"P=$p physical_reads=$reads delivered=${consumed.sum}; other lanes drained while lane 0 stalled")
        }
    }
  }
}
