package generator

import chisel3._
import chiseltest._
import java.nio.file.Paths
import model.{AddNode, ModelLoader, QuantizedTensorSpec}
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils._

class NodeTopAddSpec extends AnyFlatSpec with ChiselScalatestTester {
  private val model = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))

  for (p <- Seq(1, 4, 16, 32)) {
    it should s"pair isolated Add operands through stalls, reset and repeated partial tensors at P=$p" in {
      val n = 35
      val primary = QuantizedTensorSpec("main", "int8", 8, true, 0.5, 3)
      val node = AddNode("/Add", primary, primary.copy(tensor = "skip", scale = 1.5, zeroPoint = -2),
        primary.copy(tensor = "sum", scale = 1.0, zeroPoint = -5), Seq(n), Some("relu"))
      test(new NodeTop(model, node, Seq(n), 8, Seq(n), 8, p))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        // Cancel accepted paired data before it can be drained.
        dut.io.out.ready.poke(false.B)
        dut.io.in.valid.poke(true.B)
        pokeTensorTransfer(dut.io.in, Seq.fill(n)(BigInt(127)), 0)
        dut.skip.get.foreach(_.poke((-128).S))
        dut.io.in.ready.expect(true.B)
        dut.clock.step(3)
        dut.io.in.valid.poke(false.B)
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        dut.io.out.valid.expect(false.B)

        for (run <- 0 until 2) {
          val left = (0 until n).map(i => BigInt((i * 13 + run * 31) % 256 - 128))
          val right = (0 until n).map(i => BigInt((i * 29 + run * 17) % 256 - 128))
          val expected = left.zip(right).map { case (a, b) =>
            clampSigned((divideRoundEven((a - 3) + 3 * (b + 2), 2) - 5).max(-5), 8)
          }
          val packets = tensorTransferCount(n, p)
          var sent = 0
          var received = 0
          var cycles = 0
          var stalled: Option[(Vector[BigInt], Vector[Boolean], Boolean)] = None
          while (received < packets && cycles < 1000) {
            dut.io.in.valid.poke((sent < packets).B)
            if (sent < packets) {
              pokeTensorTransfer(dut.io.in, left, sent)
              for (lane <- 0 until p)
                dut.skip.get(lane).poke(right.lift(sent * p + lane).getOrElse(BigInt(0)).S)
            }
            val ready = cycles % 5 == 4
            dut.io.out.ready.poke(ready.B)
            val accepted = sent < packets && dut.io.in.ready.peek().litToBoolean
            if (dut.io.out.valid.peek().litToBoolean) {
              val packet = (dut.io.out.bits.data.map(_.peek().litValue).toVector,
                dut.io.out.bits.laneValid.map(_.peek().litToBoolean).toVector,
                dut.io.out.bits.last.peek().litToBoolean)
              stalled.foreach(previous => assert(packet == previous, "Stalled Add output changed"))
              expectTensorTransfer(dut.io.out, expected, received)
              stalled = if (ready) None else Some(packet)
              if (ready) received += 1
            } else assert(stalled.isEmpty)
            dut.clock.step()
            if (accepted) sent += 1
            cycles += 1
          }
          assert(sent == packets && received == packets)
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(true.B)
          dut.io.out.valid.expect(false.B)
          dut.clock.step(3)
          dut.io.out.valid.expect(false.B)
        }
      }
    }
  }
}
