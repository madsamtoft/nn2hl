package fpga

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer
import testutil.SimulationBackend

class TensorUartBridgeSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "fixed-length tensor UART transport"

  // Eight clocks/bit accelerates transport only; UartSpec and the saved-model
  // RTL replay separately retain the production 100 MHz / 1000000 divisor.
  private class Driver(dut: TensorUartBridge, p: Int) {
    var cycle = 0
    var allowInput = true
    val inputs = ArrayBuffer.empty[(Seq[Int], Boolean)]
    var pending = List.empty[(Seq[Int], Boolean)]
    var expected = Seq.empty[Int]
    var frames = 0
    private var frameCycle = -1
    private var stalled = Option.empty[(Seq[Int], Boolean)]

    def reset(): Unit = {
      dut.io.rx.poke(true.B)
      dut.io.modelIn.ready.poke(false.B)
      dut.io.modelOut.valid.poke(false.B)
      dut.io.inferenceCycles.valid.poke(false.B)
      dut.io.inferenceCycles.bits.poke(0.U)
      dut.io.modelOut.bits.last.poke(false.B)
      for (i <- 0 until p) {
        dut.io.modelOut.bits.data(i).poke(0.S)
        dut.io.modelOut.bits.laneValid(i).poke(false.B)
      }
      dut.reset.poke(true.B); dut.clock.step(3); dut.reset.poke(false.B)
      inputs.clear(); pending = Nil; expected = Seq.empty; frames = 0
      frameCycle = -1; stalled = None
      dut.io.fault.expect(false.B); dut.io.tx.expect(true.B)
    }

    def tick(n: Int = 1): Unit = for (_ <- 0 until n) {
      dut.io.modelIn.ready.poke((allowInput && cycle % 11 > 2).B)
      dut.io.modelOut.valid.poke(pending.nonEmpty.B)
      pending.headOption.foreach { case (values, last) =>
        dut.io.modelOut.bits.last.poke(last.B)
        for (i <- 0 until p) {
          dut.io.modelOut.bits.data(i).poke((if (i < values.size) values(i).toByte.toInt else 0).S)
          dut.io.modelOut.bits.laneValid(i).poke((i < values.size).B)
        }
      }
      val valid = dut.io.modelIn.valid.peek().litToBoolean
      val ready = dut.io.modelIn.ready.peek().litToBoolean
      val packet = ((0 until p).filter(i => dut.io.modelIn.bits.laneValid(i).peek().litToBoolean)
        .map(i => dut.io.modelIn.bits.data(i).peek().litValue.toInt & 255),
        dut.io.modelIn.bits.last.peek().litToBoolean)
      if (!dut.io.fault.peek().litToBoolean) stalled.foreach { old =>
        assert(valid && packet == old, s"Input packet changed under backpressure at $cycle")
      }
      stalled = if (valid && !ready) Some(packet) else None
      if (valid && ready) inputs += packet
      if (pending.nonEmpty && dut.io.modelOut.ready.peek().litToBoolean) pending = pending.tail

      val tx = dut.io.tx.peek().litToBoolean
      if (frameCycle < 0 && !tx) {
        assert(frames < expected.size, s"Early or extra serial byte at $cycle")
        frameCycle = 0
      }
      if (frameCycle >= 0) {
        val bit = frameCycle / 8
        val level = if (bit == 0) false else if (bit == 9) true else ((expected(frames) >> (bit - 1)) & 1) != 0
        assert(tx == level, s"Wrong serial bit: byte=$frames bit=$bit cycle=$cycle")
      }
      dut.clock.step(); cycle += 1
      if (frameCycle >= 0) {
        frameCycle += 1
        if (frameCycle == 80) { frames += 1; frameCycle = -1 }
      }
    }

    def byte(value: Int, stop: Boolean = true): Unit = {
      (Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0) ++ Seq(stop)).foreach { bit =>
        dut.io.rx.poke(bit.B); tick(8)
      }
      dut.io.rx.poke(true.B)
    }

    def output(values: Seq[Int], cycles: BigInt = BigInt("fedcba9876543210", 16)): Unit = {
      dut.io.inferenceCycles.valid.poke(true.B)
      dut.io.inferenceCycles.bits.poke(cycles.U)
      expected = values ++ (0 until 8).map(i => ((cycles >> (8 * i)) & 255).toInt); frames = 0
      pending = values.grouped(p).toList.zipWithIndex.map { case (packet, i) =>
        (packet, (i + 1) * p >= values.size)
      }
    }

    def finish(idleCycles: Int = 100): Unit = {
      var waited = 0
      while ((frames < expected.size || pending.nonEmpty) && waited < expected.size * 100 + 1000) { tick(); waited += 1 }
      assert(frames == expected.size && pending.isEmpty, "UART response watchdog")
      tick(idleCycles) // Default exceeds an extra frame; any extra byte fails.
      dut.io.fault.expect(false.B)
    }
  }

  for (p <- Seq(1, 2, 4)) {
    it should s"accept two 784-byte requests and emit ten tensor bytes followed by eight cycle bytes at P=$p" in {
      test(new TensorUartBridge(784, 10, p, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(200000)
        val d = new Driver(dut, p); d.reset()
        for (transaction <- 0 until 2) {
          val values = (0 until 784).map(i => (i * 37 + transaction * 13) & 255)
          val before = d.inputs.size
          values.take(783).foreach(d.byte(_))
          d.tick(100)
          assert(!d.inputs.drop(before).exists(_._2), "Partial tensor marked complete")
          dut.io.tx.expect(true.B); dut.io.modelOut.ready.expect(false.B)
          d.byte(values.last); d.tick(10)
          val accepted = d.inputs.drop(before)
          assert(accepted.flatMap(_._1).toSeq == values)
          assert(accepted.map(_._2).toSeq == (Seq.fill(accepted.size - 1)(false) :+ true))
          d.output((0 until 10).map(i => (i * 19 + transaction * 64) & 255),
            BigInt("fedcba9876543210", 16) + transaction)
          // Next request starts as soon as the final stop ends, without a guard.
          d.finish(if (transaction == 0) 0 else 100)
        }
      }
    }
  }

  for (p <- Seq(1, 2, 4)) {
    it should s"quantize raw UART bytes before packing, recover reset and retain metadata at P=$p" in {
      val table = (0 until 256).map(i => (i * 73 + 129) & 255)
      test(new TensorUartBridge(257, 10, p, 800, 100, Some(table)))
        .withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
          dut.clock.setTimeout(100000)
          val d = new Driver(dut, p); d.reset()
          Seq(1, 255, 0).foreach(d.byte(_)); d.reset()
          for (_ <- 0 until 2) {
            val before = d.inputs.size
            val values = (0 until 257).map(_ & 255)
            values.foreach(d.byte(_)); d.tick(20)
            val accepted = d.inputs.drop(before)
            assert(accepted.flatMap(_._1).toSeq == values.map(table))
            assert(accepted.count(_._2) == 1 && accepted.last._2)
            d.output((0 until 10).map(i => i + 128), BigInt("fedcba9876543210", 16))
            d.finish()
          }
        }
    }
  }

  it should "hold full and partial input packets under stalls and serialize a partial final output packet" in {
    test(new TensorUartBridge(5, 6, 4, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(5000)
      val d = new Driver(dut, 4); d.reset(); d.allowInput = false
      Seq(0x80, 0xff, 0, 0x7f, 0xa5).foreach(d.byte(_))
      d.tick(100); assert(d.inputs.isEmpty); dut.io.fault.expect(false.B)
      d.allowInput = true; d.tick(20)
      assert(d.inputs.toSeq == Seq((Seq(0x80, 0xff, 0, 0x7f), false), (Seq(0xa5), true)))
      d.output(Seq(0xff, 0x80, 0, 0x7f, 0x55, 0xaa)); d.finish()
    }
  }

  it should "latch framing and overrun faults and recover complete transactions after reset" in {
    test(new TensorUartBridge(2, 1, 1, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(5000)
      val d = new Driver(dut, 1); d.reset()
      d.byte(0x55, stop = false); d.tick(10)
      dut.io.fault.expect(true.B); d.tick(100); dut.io.fault.expect(true.B)
      d.reset(); d.allowInput = false
      Seq(0x80, 0xff, 0x7f).foreach(d.byte(_)); d.tick(10)
      dut.io.fault.expect(true.B)
      d.allowInput = true; d.tick(100); dut.io.fault.expect(true.B)
      d.reset(); Seq(0x55, 0xaa).foreach(d.byte(_)); d.tick(10)
      assert(d.inputs.flatMap(_._1).toSeq == Seq(0x55, 0xaa))
      d.output(Seq(0x80)); d.finish()
    }
  }

  it should "fault on unsolicited input while computing and cancel a partial request on reset" in {
    test(new TensorUartBridge(2, 1, 1, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(5000)
      val d = new Driver(dut, 1); d.reset()
      d.byte(0x55); d.tick(100)
      assert(d.inputs.toSeq == Seq((Seq(0x55), false)))
      dut.io.tx.expect(true.B); dut.io.modelOut.ready.expect(false.B)
      d.reset(); Seq(0x80, 0xff).foreach(d.byte(_)); d.tick(10)
      d.byte(0x11); d.tick(10); dut.io.fault.expect(true.B)
      d.reset(); Seq(0xaa, 0x55).foreach(d.byte(_)); d.tick(10)
      assert(d.inputs.flatMap(_._1).toSeq == Seq(0xaa, 0x55))
      d.output(Seq(0x7f)); d.finish()
    }
  }

  it should "reject empty, noncontiguous, short and incorrectly terminated model outputs" in {
    for ((mask, last) <- Seq(0 -> false, 5 -> false, 3 -> false, 15 -> true, 7 -> false)) {
      test(new TensorUartBridge(1, 3, 4, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(1000)
        val d = new Driver(dut, 4); d.reset(); d.byte(0x55); d.tick(10)
        dut.io.modelOut.valid.poke(true.B); dut.io.modelOut.bits.last.poke(last.B)
        for (i <- 0 until 4) dut.io.modelOut.bits.laneValid(i).poke(((mask & (1 << i)) != 0).B)
        dut.io.modelOut.ready.expect(true.B); dut.clock.step()
        dut.io.fault.expect(true.B)
        dut.io.modelOut.valid.poke(false.B); dut.clock.step(100)
        dut.io.fault.expect(true.B); dut.io.tx.expect(true.B)
      }
    }
  }

  it should "cancel an active response on reset and accept a complete replacement request" in {
    test(new TensorUartBridge(1, 2, 1, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(5000)
      val d = new Driver(dut, 1); d.reset(); d.byte(0x55); d.tick(10)
      d.output(Seq(0, 0xff)); d.tick(20)
      dut.io.tx.expect(false.B) // First zero byte is in flight.
      d.reset(); d.tick(100); dut.io.tx.expect(true.B)
      d.byte(0xaa); d.tick(10)
      assert(d.inputs.toSeq == Seq((Seq(0xaa), true)))
      d.output(Seq(0x80, 0x7f)); d.finish()
    }
  }

  it should "serialize 784 output bytes before metadata without buffering the tensor" in {
    test(new TensorUartBridge(1, 784, 4, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(100000)
      val d = new Driver(dut, 4); d.reset(); d.byte(0x55); d.tick(10)
      d.output((0 until 784).map(i => i & 255), (BigInt(1) << 64) - 1)
      d.finish()
    }
  }

  it should "cancel metadata in flight on reset and keep the next response associated" in {
    test(new TensorUartBridge(1, 1, 1, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(5000)
      val d = new Driver(dut, 1); d.reset(); d.byte(0x55); d.tick(10)
      d.output(Seq(0x80), BigInt("8877665544332211", 16))
      while (d.frames < 3) d.tick()
      d.tick(10); d.reset(); d.tick(100)
      d.byte(0xaa); d.tick(10)
      d.output(Seq(0x7f), BigInt("0123456789abcdef", 16)); d.finish()
    }
  }

  it should "hold the captured metadata while TX is busy even if the upstream status changes" in {
    test(new TensorUartBridge(1, 2, 1, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      val d = new Driver(dut, 1); d.reset(); d.byte(0x55); d.tick(10)
      d.output(Seq(0x80, 0xff), BigInt("fedcba9876543210", 16))
      while (d.frames < 3) d.tick()
      dut.io.inferenceCycles.bits.poke(0.U)
      dut.io.inferenceCycles.valid.poke(false.B)
      d.finish()
    }
  }

  it should "require a valid measurement rather than transmitting invented metadata" in {
    test(new TensorUartBridge(1, 1, 1, 800, 100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      val d = new Driver(dut, 1); d.reset(); d.byte(0x55); d.tick(10)
      d.output(Seq(0x80)); dut.io.inferenceCycles.valid.poke(false.B)
      d.tick(10); dut.io.fault.expect(true.B)
      d.reset(); d.byte(0xaa); d.tick(10); d.output(Seq(0x7f)); d.finish()
    }
  }
}
