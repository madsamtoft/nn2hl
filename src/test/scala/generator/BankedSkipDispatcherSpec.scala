package generator

import chisel3._
import chiseltest._
import memory.BankedReadResponse
import interfaces.StreamPort
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable

class BankedSkipDispatcherSpec extends AnyFlatSpec with ChiselScalatestTester {
  for (p <- Seq(2, 4)) {
    it should s"join independently accepted and delayed Skip responses without losing credits at P=$p" in {
      test(new BankedReadDispatcher(32, p, 8, 4, depth = 4, withSkip = true))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        case class Reply(mask: Vector[Boolean], data: Vector[Int], due: Int)
        val primary = mutable.Queue.empty[Reply]
        val skip = mutable.Queue.empty[Reply]
        val assigned = Array.fill(p)(0)
        val consumed = Array.fill(p)(0)
        var ticks = 0
        var splitAccepts = 0
        def drive(port: StreamPort[BankedReadResponse], replies: mutable.Queue[Reply]): Boolean = {
          val head = replies.headOption.filter(_.due <= ticks)
          port.valid.poke(head.nonEmpty.B); port.bits.tag.poke(0.U)
          for (l <- 0 until p) {
            port.bits.laneValid(l).poke(head.exists(_.mask(l)).B)
            port.bits.data(l).poke(head.map(_.data(l)).getOrElse(0).S)
          }
          head.nonEmpty
        }
        while (consumed.indices.exists(l => consumed(l) < 11 + l) && ticks < 2000) {
          for (l <- 0 until p) {
            val n = assigned(l)
            val r = dut.io.requests(l)
            r.address(0).poke(n.U); r.enable(0).poke(true.B)
            r.laneValid(0).poke((n < 11 + l).B); r.paddingValue.poke(0.S)
            r.first.poke((n == 0).B); r.endGroup.poke(true.B); r.last.poke((n == 10 + l).B)
            dut.skipAddresses.get(l).poke((n + 16).U)
            dut.io.operands(l).ready.poke((ticks > 40 + l * 3 && ticks % (3 + l) != 0).B)
          }
          dut.io.read.ready.poke((primary.size < 4 && ticks % 5 != 0).B)
          dut.skipRead.get.ready.poke((skip.size < 4 && ticks % 7 >= 3).B)
          val havePrimary = drive(dut.io.response, primary)
          val haveSkip = drive(dut.skipResponse.get, skip)
          val consumePrimary = havePrimary && dut.io.response.ready.peek().litToBoolean
          val consumeSkip = haveSkip && dut.skipResponse.get.ready.peek().litToBoolean
          assert(consumePrimary == consumeSkip)
          val readFire = dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean
          val skipFire = dut.skipRead.get.valid.peek().litToBoolean && dut.skipRead.get.ready.peek().litToBoolean
          if (readFire != skipFire) splitAccepts += 1
          if (readFire) primary.enqueue(Reply(dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector,
            dut.io.read.bits.address.map(_.peek().litValue.toInt - 30).toVector, ticks + 1))
          if (skipFire) skip.enqueue(Reply(dut.skipRead.get.bits.laneValid.map(_.peek().litToBoolean).toVector,
            dut.skipRead.get.bits.address.map(_.peek().litValue.toInt + 20).toVector, ticks + 6))
          for (l <- 0 until p) {
            if (dut.io.advance(l).peek().litToBoolean) assigned(l) += 1
            val out = dut.io.operands(l)
            if (out.valid.peek().litToBoolean) {
              val n = consumed(l)
              out.bits.data(0).expect((n - 30).S)
              dut.skipData.get(l).expect((n + 36).S)
              out.bits.first.expect((n == 0).B); out.bits.endGroup.expect(true.B)
              out.bits.last.expect((n == 10 + l).B)
              if (out.ready.peek().litToBoolean) consumed(l) += 1
            }
          }
          if (consumePrimary) primary.dequeue()
          if (consumeSkip) skip.dequeue()
          dut.clock.step(); ticks += 1
        }
        assert(consumed.indices.forall(l => consumed(l) == 11 + l))
        assert(splitAccepts > 0)
        dut.io.busy.expect(false.B)
        dut.io.reserved.foreach(_.expect(0.U))
        // Cancel a partially issued pair. Neither its sent flags nor its credits survive.
        for (l <- 0 until p) {
          dut.io.requests(l).laneValid(0).poke(true.B)
          dut.io.operands(l).ready.poke(false.B)
        }
        dut.io.response.valid.poke(false.B); dut.skipResponse.get.valid.poke(false.B)
        dut.io.read.ready.poke(true.B); dut.skipRead.get.ready.poke(false.B)
        dut.clock.step(3)
        for (l <- 0 until p) dut.io.requests(l).laneValid(0).poke(false.B)
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        dut.io.busy.expect(false.B); dut.io.read.valid.expect(false.B)
        dut.skipRead.get.valid.expect(false.B); dut.io.reserved.foreach(_.expect(0.U))
      }
    }
  }
}
