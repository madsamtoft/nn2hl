package operators

import chisel3._
import chiseltest._
import model.{AddNode, QuantizedTensorSpec}
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils.{clampSigned, divideRoundEven}

class QuantizedAddSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "quantized residual Add"

  it should "retain the accepted Skip pair and cancel both occupied stages on reset" in {
    val primary = QuantizedTensorSpec("main", "int8", 8, true, 0.5, 3)
    val node = AddNode("paired", primary, primary.copy(tensor = "skip", scale = 1.5, zeroPoint = -2),
      primary.copy(tensor = "out", scale = 1.0, zeroPoint = -5), Seq(3), None)
    test(new QuantizedAdd(node, 32, pipelineOperands = true))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.out.ready.poke(false.B)
      dut.io.in.valid.poke(true.B)
      dut.io.in.bits.data(0).poke(4.S); dut.skip.poke((-2).S)
      dut.io.in.bits.laneValid(0).poke(true.B); dut.io.in.bits.last.poke(false.B)
      dut.io.in.ready.expect(true.B); dut.clock.step()
      dut.io.out.valid.expect(false.B)
      dut.io.in.bits.data(0).poke(6.S); dut.io.in.bits.last.poke(true.B)
      dut.io.in.ready.expect(true.B); dut.clock.step()
      dut.io.in.valid.poke(false.B)
      for (value <- Seq(127, -128, 19)) {
        dut.skip.poke(value.S)
        dut.io.in.ready.expect(false.B)
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.data(0).expect((-5).S)
        dut.io.out.bits.last.expect(false.B)
        dut.clock.step()
      }
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
      dut.io.out.valid.expect(false.B)
      dut.io.in.valid.poke(true.B)
      dut.io.in.bits.data(0).poke(2.S); dut.skip.poke((-1).S)
      dut.io.in.bits.laneValid(0).poke(false.B); dut.io.in.bits.last.poke(true.B)
      dut.io.in.ready.expect(true.B); dut.clock.step()
      dut.io.in.valid.poke(false.B); dut.skip.poke(127.S); dut.clock.step()
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.data(0).expect((-4).S)
      dut.io.out.bits.laneValid(0).expect(false.B); dut.io.out.bits.last.expect(true.B)
      dut.clock.step(2)
      dut.io.out.bits.data(0).expect((-4).S)
      dut.io.out.ready.poke(true.B); dut.clock.step()
      dut.io.out.valid.expect(false.B)
    }
  }

  for (pipeline <- Seq(false, true); relu <- Seq(false, true); width <- Seq(8, 16, 32)) {
    it should s"round a widened sum once and preserve stalled packets at INT$width with ReLU=$relu and operands=$pipeline" in {
      val q = QuantizedTensorSpec("main", s"int$width", width, true, 0.5, 3)
      val node = AddNode("add", q, q.copy(tensor = "skip", scale = 1.5, zeroPoint = -2),
        q.copy(tensor = "out", dataType = "int8", bits = 8, scale = 1.0, zeroPoint = -5), Seq(7),
        if (relu) Some("relu") else None)
      val maximum = (BigInt(1) << (width - 1)) - 1
      val minimum = -(BigInt(1) << (width - 1))
      val left = Seq[BigInt](4, 6, 2, 0, 6, maximum, minimum)
      val right = Seq[BigInt](-2, -2, -2, -2, -1, maximum, minimum)
      val expected = left.zip(right).map { case (a, b) =>
        val shifted = divideRoundEven((a - 3) + 3 * (b + 2), 2) - 5
        clampSigned(if (relu) shifted.max(-5) else shifted, 8)
      }
      test(new QuantizedAdd(node, 32, pipelineOperands = pipeline)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        var sent = 0
        var received = 0
        var cycles = 0
        var stalled: Option[(BigInt, Boolean, Boolean)] = None
        while (received < left.size && cycles < 200) {
          val index = sent min (left.size - 1)
          dut.io.in.valid.poke((sent < left.size).B)
          dut.io.in.bits.data(0).poke(left(index).S)
          dut.skip.poke(right(index).S)
          dut.io.in.bits.laneValid(0).poke((index != 3).B)
          dut.io.in.bits.last.poke((index == left.size - 1).B)
          val ready = cycles % 5 == 0
          dut.io.out.ready.poke(ready.B)
          val valid = dut.io.out.valid.peek().litToBoolean
          if (valid) {
            val packet = (dut.io.out.bits.data(0).peek().litValue,
              dut.io.out.bits.laneValid(0).peek().litToBoolean, dut.io.out.bits.last.peek().litToBoolean)
            stalled.foreach(previous => assert(packet == previous))
            assert(packet == ((expected(received), received != 3, received == left.size - 1)))
            stalled = if (ready) None else Some(packet)
            if (ready) received += 1
          } else assert(stalled.isEmpty)
          if (sent < left.size && dut.io.in.ready.peek().litToBoolean) sent += 1
          dut.clock.step()
          cycles += 1
        }
        assert(sent == left.size && received == left.size)
      }
    }
  }

  for (pipeline <- Seq(false, true); (fractionalBits, relu) <- Seq((2, false), (32, false), (52, true))) {
    it should s"match every INT8 operand pair with nonzero zero points at F=$fractionalBits and ReLU=$relu and operands=$pipeline" in {
      val primary = QuantizedTensorSpec("main", "int8", 8, true, 0.31, -17)
      val secondary = primary.copy(tensor = "skip", scale = 0.17, zeroPoint = 27)
      val output = primary.copy(tensor = "out", scale = 0.93, zeroPoint = -3)
      val node = AddNode("exact_products", primary, secondary, output, Seq(65536),
        if (relu) Some("relu") else None)
      val denominator = BigInt(1) << fractionalBits
      def coefficient(scale: Double): BigInt =
        BigInt(math.floor(scale / output.scale * math.pow(2, fractionalBits) + 0.5).toLong)
      val primaryCoefficient = coefficient(primary.scale)
      val secondaryCoefficient = coefficient(secondary.scale)
      def signed(raw: Int): Int = if (raw < 128) raw else raw - 256
      def expected(index: Int): BigInt = {
        val sum = (BigInt(signed(index >> 8)) - primary.zeroPoint) * primaryCoefficient +
          (BigInt(signed(index & 255)) - secondary.zeroPoint) * secondaryCoefficient
        val shifted = divideRoundEven(sum, denominator) + output.zeroPoint
        clampSigned(if (relu) shifted.max(output.zeroPoint) else shifted, 8)
      }
      test(new QuantizedAdd(node, fractionalBits, pipelineOperands = pipeline)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        var sent = 0
        var received = 0
        var cycles = 0
        var stalled: Option[(BigInt, Boolean, Boolean)] = None
        while (received < 65536 && cycles < 100000) {
          val index = sent min 65535
          dut.io.in.valid.poke((sent < 65536).B)
          dut.io.in.bits.data(0).poke(signed(index >> 8).S)
          dut.skip.poke(signed(index & 255).S)
          dut.io.in.bits.laneValid(0).poke((index % 17 != 3).B)
          dut.io.in.bits.last.poke((index == 65535).B)
          val ready = cycles % 11 != 3
          dut.io.out.ready.poke(ready.B)
          if (dut.io.out.valid.peek().litToBoolean) {
            val packet = (dut.io.out.bits.data(0).peek().litValue,
              dut.io.out.bits.laneValid(0).peek().litToBoolean, dut.io.out.bits.last.peek().litToBoolean)
            stalled.foreach(previous => assert(packet == previous))
            assert(packet == ((expected(received), received % 17 != 3, received == 65535)))
            stalled = if (ready) None else Some(packet)
            if (ready) received += 1
          } else assert(stalled.isEmpty)
          if (sent < 65536 && dut.io.in.ready.peek().litToBoolean) sent += 1
          dut.clock.step()
          cycles += 1
        }
        assert(sent == 65536 && received == 65536)
      }
    }
  }
}
