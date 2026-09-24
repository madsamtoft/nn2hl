package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import operators.helper.TensorStreamIO
import helper.RandomTestUtils.writeHex
import topHelper.DataTypes._
import java.nio.file.Files

class PingPongPipelineTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Ping-pong layer inputs"

  // Keep output blocked initially: two tensors must be accepted before any
  // output is consumed, and the third must wait. Then exercise stalls and wraps.
  private def stream(clock: Clock, io: TensorStreamIO,
                     inputs: Seq[Seq[Int]], outputs: Seq[Seq[Int]], lanes: Int): Unit = {
    val inputBeats = inputs.flatMap(_.grouped(lanes).toSeq)
    val outputBeats = outputs.flatMap(_.grouped(lanes).toSeq)
    val inPerTensor = (inputs.head.size + lanes - 1) / lanes
    val outPerTensor = (outputs.head.size + lanes - 1) / lanes
    var sent = 0
    var received = 0
    var cycle = 0
    val random = new scala.util.Random(71)
    while (received < outputBeats.size && cycle < 10000) {
      io.in.valid.poke((sent < inputBeats.size).B)
      if (sent < inputBeats.size) {
        val beat = inputBeats(sent)
        for (lane <- 0 until lanes) {
          io.in.bits.laneValid(lane).poke((lane < beat.size).B)
          io.in.bits.data(lane).poke(beat.lift(lane).getOrElse(0).S)
        }
        io.in.bits.last.poke((sent % inPerTensor == inPerTensor - 1).B)
      }
      val ready = cycle >= 100 && random.nextBoolean()
      io.out.ready.poke(ready.B)
      if (cycle == 99) {
        assert(sent == 2 * inPerTensor, "Second tensor was not prefetched, or active bank overwritten")
        io.in.ready.expect(false.B)
      }
      val inFire = sent < inputBeats.size && io.in.ready.peek().litToBoolean
      val outValid = io.out.valid.peek().litToBoolean
      if (outValid) {
        val beat = outputBeats(received)
        for (lane <- 0 until lanes) {
          io.out.bits.laneValid(lane).expect((lane < beat.size).B)
          if (lane < beat.size) io.out.bits.data(lane).expect(beat(lane).S)
        }
        io.out.bits.last.expect((received % outPerTensor == outPerTensor - 1).B)
      }
      clock.step()
      if (inFire) sent += 1
      if (outValid && ready) received += 1
      cycle += 1
    }
    assert(received == outputBeats.size && sent == inputBeats.size)
    io.in.valid.poke(false.B)
    clock.step(3)
    io.out.valid.expect(false.B)
  }

  it should "overlap Linear input with compute and preserve stalled output" in {
    val weights = Seq(1, -2, 3, 2, 1, -1)
    val biases = Seq(4, -3)
    val wf = writeHex(weights.map(BigInt(_)), weightBitWidth)
    val bf = writeHex(biases.map(BigInt(_)), biasBitWidth)
    try {
      test(new Linear(3, 2, 2, wf.toString, bf.toString))
        .withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>
          val inputs = (0 until 6).map(i => Seq(i + 1, 2 - i, i - 3))
          val outputs = inputs.map(x => (0 until 2).map(o =>
            biases(o) + x.zip(weights.slice(o * 3, o * 3 + 3)).map { case (a, b) => a * b }.sum))
          stream(dut.clock, dut.io, inputs, outputs, 2)
        }
    } finally { Files.deleteIfExists(wf); Files.deleteIfExists(bf) }
  }

  it should "overlap Conv inputs and resolve stride-induced stripe conflicts" in {
    val wf = writeHex(Seq(BigInt(2)), weightBitWidth)
    val bf = writeHex(Seq(BigInt(-1)), biasBitWidth)
    try {
      // Two output lanes read input columns 0 and 2: same stripe, different rows.
      test(new Conv(1, 1, 1, 5, 1, 2, 0, 2, wf.toString, bf.toString))
        .withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>
          val inputs = (0 until 6).map(i => (0 until 5).map(j => i * 5 + j - 10))
          val outputs = inputs.map(x => Seq(x(0), x(2), x(4)).map(_ * 2 - 1))
          stream(dut.clock, dut.io, inputs, outputs, 2)
        }
    } finally { Files.deleteIfExists(wf); Files.deleteIfExists(bf) }
  }
}
