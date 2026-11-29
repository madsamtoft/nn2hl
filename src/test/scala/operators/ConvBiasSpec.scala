package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ConvBiasSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Conv bias lifetime"

  for (taps <- Seq(1, 3)) {
    it should s"preserve changing biases with $taps taps, bubbles and output stalls" in {
      test(new Conv(taps)) { dut =>
        val groups = 12
        def activation(g: Int, t: Int): Int = g - 5 + t
        def weight(g: Int, t: Int): Int = if ((g + t) % 2 == 0) 3 else -2
        def bias(g: Int): Int = if (g % 2 == 0) 101 + g else -203 - g
        val expected = (0 until groups).map { g =>
          bias(g) + (0 until taps).map(t => activation(g, t) * weight(g, t)).sum
        }
        var sent = 0
        var received = 0
        var cycle = 0
        var responseWeight = 0
        var responseBias = 0
        var presenting = false
        var stalledCycles = 0
        var held: Option[(BigInt, Boolean, Boolean)] = None
        while (received < groups && cycle < 500) {
          // Keep an offered operand stable until accepted. Supply parameters
          // exactly one cycle after acceptance, poisoning all other responses.
          if (sent < groups * taps && cycle % 7 != 0) presenting = true
          val g = sent / taps
          val t = sent % taps
          dut.io.in.valid.poke(presenting.B)
          dut.io.in.bits.data(0).poke(activation(g, t).S)
          dut.io.in.bits.laneValid(0).poke(true.B)
          dut.io.in.bits.first.poke((t == 0).B)
          dut.io.in.bits.endGroup.poke((t == taps - 1).B)
          dut.io.in.bits.last.poke((sent == groups * taps - 1).B)
          dut.parameters.weight.poke(responseWeight.S)
          dut.parameters.bias.poke(responseBias.S)
          val ready = cycle % 11 >= 5
          dut.io.out.ready.poke(ready.B)
          val valid = dut.io.out.valid.peek().litToBoolean
          val payload = (dut.io.out.bits.data(0).peek().litValue,
            dut.io.out.bits.laneValid(0).peek().litToBoolean,
            dut.io.out.bits.last.peek().litToBoolean)
          held.foreach { previous =>
            assert(valid, "Stalled output lost valid")
            assert(payload == previous, "Stalled output changed")
          }
          held = if (valid && !ready) Some(payload) else None
          if (valid) {
            assert(received < groups)
            assert(payload == ((BigInt(expected(received)), true, received == groups - 1)))
            if (ready) received += 1 else stalledCycles += 1
          }
          val fire = presenting && dut.io.in.ready.peek().litToBoolean
          val nextWeight = if (fire) weight(g, t) else -99
          val nextBias = if (fire && t == 0) bias(g) else 123456
          dut.clock.step()
          responseWeight = nextWeight
          responseBias = nextBias
          if (fire) { sent += 1; presenting = false }
          cycle += 1
        }
        assert(received == groups, "Timed out waiting for results")
        assert(sent == groups * taps)
        assert(stalledCycles > 0, "Test must exercise output backpressure")
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(true.B)
        dut.clock.step(3)
        dut.io.out.valid.expect(false.B)
      }
    }
  }
}
