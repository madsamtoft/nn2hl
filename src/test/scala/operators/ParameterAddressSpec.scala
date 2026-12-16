package operators

import chisel3._
import chisel3.util.log2Ceil
import chiseltest._
import interfaces.{TraversalOperatorIO, ScalarParameterResponse}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import org.scalatest.flatspec.AnyFlatSpec
import testutil.RandomTestUtils.writeHex

/** Observe the actual synchronous memory requests without changing production IO. */
class ParameterReadProbe(weights: Int, biases: Int) extends Bundle {
  val weightAddress = UInt(math.max(1, log2Ceil(weights)).W)
  val biasAddress = UInt(math.max(1, log2Ceil(biases)).W)
  val weightEnable = Bool()
  val biasEnable = Bool()
  val weightResponse = SInt(8.W)
  val biasResponse = SInt(32.W)
}

class ObservedConv(ic: Int, oc: Int, h: Int, w: Int, k: Int, stride: Int, padding: Int,
                   weights: String, biases: String)
    extends generator.StoredConv(control.Window(ic, oc, h, w, k, stride, padding), weights, biases) {
  val reads = IO(Output(new ParameterReadProbe(oc * ic * k * k, oc)))
  reads.weightAddress := weightMem.io.address
  reads.biasAddress := biasMem.io.address
  reads.weightEnable := weightMem.io.enable
  reads.biasEnable := biasMem.io.enable
  reads.weightResponse := weightMem.io.data.asSInt
  reads.biasResponse := biasMem.io.data.asSInt
}

class ObservedLinear(inputs: Int, outputs: Int, weights: String, biases: String)
    extends generator.StoredLinear(inputs, outputs, weights, biases) {
  val reads = IO(Output(new ParameterReadProbe(inputs * outputs, outputs)))
  reads.weightAddress := weightMem.io.address
  reads.biasAddress := biasMem.io.address
  reads.weightEnable := weightMem.io.enable
  reads.biasEnable := biasMem.io.enable
  reads.weightResponse := weightMem.io.data.asSInt
  reads.biasResponse := biasMem.io.data.asSInt
}

/** No ROM or output traversal: parameters can describe arbitrary assigned work. */
class ExternalParameterHarness(taps: Int, convolution: Boolean) extends Module {
  val io = IO(new TraversalOperatorIO(1, 8, 32))
  val parameters = IO(Input(new ScalarParameterResponse(8, 32)))
  if (convolution) {
    val core = Module(new Conv(taps))
    core.io <> io
    core.parameters := parameters
  } else {
    val core = Module(new Linear(taps))
    core.io <> io
    core.parameters := parameters
  }
}

class ParameterAddressSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "parameter addressing and stream timing"

  private val expectedTraces = {
    val source = scala.io.Source.fromResource("parameter-address-traces.txt")
    try source.getLines().filterNot(_.startsWith("#")).filter(_.nonEmpty).map { line =>
      val Array(key, hash) = line.split(" ")
      key -> hash
    }.toMap finally source.close()
  }

  // Model both elastic stages before the result register.
  private class ConvSchedule(taps: Int) {
    private var operand = Option.empty[Int]
    private var compute = Option.empty[Int]
    private var result = Option.empty[Int]

    def output: Option[Int] = result
    def ready(outputReady: Boolean): Boolean =
      operand.isEmpty || compute.isEmpty || result.isEmpty || outputReady

    def heldOperand(outputReady: Boolean): Option[Int] =
      operand.filter(_ => compute.nonEmpty && result.nonEmpty && !outputReady)

    def advance(accepted: Option[Int], outputReady: Boolean): Unit = {
      val step = result.isEmpty || outputReady
      val acceptOperand = ready(outputReady)
      if (step) result = compute.filter(_ % taps == taps - 1)
      if (compute.isEmpty || step) compute = operand
      if (acceptOperand) operand = accepted
    }
  }

  // The final feature passes through ROM response capture and MAC commit
  // before the result becomes visible. The next neuron waits for acceptance.
  private class LinearSchedule(taps: Int) {
    private var finalFeature: Option[(Int, Int)] = None

    def ready: Boolean = finalFeature.isEmpty
    def output(cycle: Int): Option[Int] = finalFeature.collect {
      case (index, availableAt) if cycle >= availableAt => index
    }

    def advance(cycle: Int, accepted: Option[Int], outputAccepted: Boolean): Unit = {
      if (outputAccepted) finalFeature = None
      accepted.filter(_ % taps == taps - 1).foreach { index =>
        finalFeature = Some((index, cycle + 3))
      }
    }
  }

  for (convolution <- Seq(true, false); taps <- Seq(1, 3)) {
    it should s"accept externally assigned scalar work with exact response timing (conv=$convolution, taps=$taps)" in {
      test(new ExternalParameterHarness(taps, convolution))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          val jobs = Seq(4, 1, 7, 0, 9) // deliberately not a full tensor/channel sweep
          val packets = jobs.size * taps
          def activation(i: Int): BigInt = Seq(-128, 127, -3, 11)(i % 4)
          def weight(i: Int): BigInt = Seq(127, -128, 3, -7)((jobs(i / taps) + i % taps) % 4)
          def bias(i: Int): BigInt = (BigInt(1) << 31) - 1 - jobs(i / taps)
          def expected(i: Int): BigInt = {
            val start = i / taps * taps
            val sum = bias(i) + (0 until taps).map(t => activation(start + t) * weight(start + t)).sum
            ((sum + (BigInt(1) << 31)) & ((BigInt(1) << 32) - 1)) - (BigInt(1) << 31)
          }
          def run(): Unit = {
            var sent = 0
            var received = 0
            var cycle = 0
            var pending = Option.empty[Int]
            val conv = new ConvSchedule(taps)
            val linear = new LinearSchedule(taps)
            var inputHeld = false
            while (received < jobs.size && cycle < 1000) {
              val outputReady = cycle % 11 >= 4
              val output = if (convolution) conv.output else linear.output(cycle)
              val ready = if (convolution) conv.ready(outputReady) else linear.ready
              val valid = sent < packets && (inputHeld || cycle % 7 != 2)
              dut.io.in.valid.poke(valid.B)
              dut.io.in.bits.data(0).poke(activation(sent).S)
              dut.io.in.bits.laneValid(0).poke(true.B)
              dut.io.in.bits.first.poke((sent % taps == 0).B)
              dut.io.in.bits.endGroup.poke((sent % taps == taps - 1).B)
              dut.io.in.bits.last.poke((sent == packets - 1).B)
              dut.io.out.ready.poke(outputReady.B)
              // Only the response immediately after acceptance is guaranteed.
              // Poison later cycles to verify the core's existing hold/capture.
              dut.parameters.weight.poke(pending.map(weight).getOrElse(BigInt(42)).S)
              dut.parameters.bias.poke(pending.map(bias).getOrElse(BigInt(-98765)).S)
              dut.io.in.ready.expect(ready.B)
              dut.io.out.valid.expect(output.nonEmpty.B)
              output.foreach { i =>
                dut.io.out.bits.data(0).expect(expected(i).S)
                dut.io.out.bits.last.expect((i == packets - 1).B)
                dut.io.out.bits.laneValid(0).expect(true.B)
                assert(i / taps == received)
              }
              val fire = valid && ready
              if (output.nonEmpty && outputReady) received += 1
              if (convolution) {
                conv.advance(if (fire) Some(sent) else None, outputReady)
              } else {
                linear.advance(cycle, if (fire) Some(sent) else None, output.nonEmpty && outputReady)
              }
              pending = if (fire) Some(sent) else None
              inputHeld = valid && !ready
              if (fire) sent += 1
              dut.clock.step()
              cycle += 1
            }
            assert(sent == packets && received == jobs.size)
            dut.io.in.valid.poke(false.B)
            dut.io.out.ready.poke(true.B)
            dut.clock.step(4)
            dut.io.out.valid.expect(false.B)
          }
          run()
          run() // lane-local final and restart without global output traversal
          for (elapsed <- 0 to 2) {
            dut.io.in.valid.poke(true.B)
            dut.io.in.bits.data(0).poke((-128).S)
            dut.io.in.bits.laneValid(0).poke(true.B)
            dut.io.in.bits.first.poke(true.B)
            dut.io.in.bits.endGroup.poke((taps == 1).B)
            dut.io.in.bits.last.poke((taps == 1).B)
            dut.io.out.ready.poke(false.B)
            dut.parameters.weight.poke(127.S)
            dut.parameters.bias.poke(17.S)
            dut.clock.step()
            dut.io.in.valid.poke(false.B)
            dut.clock.step(elapsed)
            dut.reset.poke(true.B)
            dut.clock.step()
            dut.reset.poke(false.B)
            run()
          }
        }
    }
  }

  // Check accepted parameters, output data and the schedule on every cycle.
  // Conv and single-feature Linear also check P=1 fingerprints.
  private def exercise(clock: Clock, io: TraversalOperatorIO, reads: ParameterReadProbe,
                       taps: Int, channels: Int, plane: Int, convolution: Boolean,
                       weights: Seq[BigInt], biases: Seq[BigInt], stalled: Boolean): Unit = {
    val outputs = channels * plane
    val packets = outputs * taps
    // Fill all three registers and offer more work even for a single tap.
    val runs = if (convolution && stalled && packets == 1) 5 else 3
    def activation(index: Int): Int = (index * 7 + index / packets * 3) % 23 - 11
    def tap(index: Int): Int = index % taps
    def channel(index: Int): Int = (index / taps % outputs) / plane
    def last(index: Int): Boolean = index % packets == packets - 1
    def expected(index: Int): BigInt = {
      val start = index - tap(index)
      biases(channel(index)) + (0 until taps).map { t =>
        BigInt(activation(start + t)) * weights(channel(index) * taps + t)
      }.sum
    }

    val digest = MessageDigest.getInstance("SHA-256")
    var sent = 0
    var received = 0
    var cycle = 0
    val conv = new ConvSchedule(taps)
    val linear = new LinearSchedule(taps)
    var delayedPacket = -1
    var delay = 0
    var outputHold = 0
    var blocked = Set.empty[String]
    var weightResponse = Option.empty[BigInt]
    var biasResponse = Option.empty[BigInt]
    while (received < outputs * runs && cycle < packets * runs * 30 + 100) {
      if (delayedPacket != sent) {
        delayedPacket = sent
        delay = if (!stalled || sent / packets % 2 == 0) 0
                else if (tap(sent) == 0 || tap(sent) == taps - 1) 2 else 1
      }
      val inputValid = sent < packets * runs && delay == 0
      val outputReady = !stalled || outputHold >= 4
      val output = if (convolution) conv.output else linear.output(cycle)
      val ready = if (convolution) conv.ready(outputReady) else linear.ready
      io.in.valid.poke(inputValid.B)
      io.in.bits.data(0).poke(activation(sent).S)
      io.in.bits.laneValid(0).poke(true.B)
      io.in.bits.first.poke((tap(sent) == 0).B)
      io.in.bits.endGroup.poke((tap(sent) == taps - 1).B)
      io.in.bits.last.poke(last(sent).B)
      io.out.ready.poke(outputReady.B)
      io.in.ready.expect(ready.B)
      io.out.valid.expect(output.nonEmpty.B)
      output.foreach { index =>
        io.out.bits.data(0).expect(expected(index).S)
        io.out.bits.laneValid(0).expect(true.B)
        io.out.bits.last.expect(last(index).B)
        assert(index / taps == received, s"Output ordering changed at cycle $cycle")
      }
      val fire = inputValid && ready
      reads.weightEnable.expect(fire.B)
      reads.biasEnable.expect((fire && tap(sent) == 0).B)
      if (fire) {
        reads.weightAddress.expect((channel(sent) * taps + tap(sent)).U)
        if (tap(sent) == 0) reads.biasAddress.expect(channel(sent).U)
      }
      if (inputValid && !ready) blocked += "input"
      // With two taps the final tap can stall inside the input register.
      val stalledInput = Option.when(inputValid && !ready)(sent)
      (stalledInput.toSeq ++ conv.heldOperand(outputReady)).foreach { index =>
        if (tap(index) == 0) blocked += "position"
        if (tap(index) > 0) blocked += "kernel"
        if (tap(index) == taps - 1) blocked += "final tap"
        if (index % (plane * taps) == 0) blocked += "channel"
        if (last(index)) blocked += "tensor"
      }
      // Deterministic trace fingerprint allows a direct pre/post implementation
      // comparison, including all valid/ready cycles and enabled memory reads.
      val readTrace = if (fire) s"${reads.weightAddress.peek().litValue},${reads.biasAddress.peek().litValue}" else "-"
      val outTrace = output.map(i => s"${io.out.bits.data(0).peek().litValue},${last(i)}").getOrElse("-")
      digest.update(s"$cycle,$inputValid,$ready,$outputReady,${output.nonEmpty},$readTrace,$outTrace\n".getBytes(StandardCharsets.UTF_8))

      if (output.nonEmpty) {
        if (outputReady) { received += 1; outputHold = 0 }
        else outputHold += 1
      }
      if (convolution) {
        conv.advance(if (fire) Some(sent) else None, outputReady)
      } else {
        linear.advance(cycle, if (fire) Some(sent) else None, output.nonEmpty && outputReady)
      }
      if (fire) {
        weightResponse = Some(weights(channel(sent) * taps + tap(sent)))
        if (tap(sent) == 0) biasResponse = Some(biases(channel(sent)))
        sent += 1
      }
      if (delay > 0) delay -= 1
      clock.step()
      weightResponse.foreach(value => reads.weightResponse.expect(value.S))
      biasResponse.foreach(value => reads.biasResponse.expect(value.S))
      cycle += 1
    }
    assert(sent == packets * runs && received == outputs * runs, "Missing transfers or timeout")
    if (stalled) {
      assert(blocked.contains("input"), "The schedule must exercise backpressure")
      if (taps <= 2 && plane > 1 && channels > 1) {
        assert(Set("position", "channel", "final tap", "tensor").subsetOf(blocked), s"Missing boundary stalls: $blocked")
        if (taps == 2) assert(blocked.contains("kernel"))
      }
    } else if (convolution) {
      assert(cycle == packets * runs + 3, "Conv must accept one tap/clock and drain in three clocks")
    } else {
      assert(cycle == outputs * runs * (taps + 3), "Linear must accept one feature per clock within each neuron")
    }
    io.in.valid.poke(false.B)
    io.out.ready.poke(true.B)
    for (_ <- 0 until 4) {
      io.out.valid.expect(false.B)
      io.in.ready.expect(true.B)
      clock.step()
    }
    val hash = digest.digest().map(b => f"${b & 0xff}%02x").mkString
    val parameterBytes = s"${weights.mkString(",")};${biases.mkString(",")}".getBytes(StandardCharsets.UTF_8)
    val signature = MessageDigest.getInstance("SHA-256").digest(parameterBytes).map(b => f"${b & 0xff}%02x").mkString
    if (convolution || taps == 1) {
      assert(expectedTraces(s"$convolution,$taps,$channels,$plane,$stalled,$signature") == hash,
        "Cycle/address/output trace changed for the expected P=1 schedule")
    }
    info(s"TRACE conv=$convolution taps=$taps channels=$channels plane=$plane stalled=$stalled cycles=$cycle sha256=$hash")
  }

  // Includes non-power-of-two planes/taps, singletons, padding and stride,
  // and two-tap kernels that can stall on the final tap while a result is held.
  for ((ic, oc, h, w, k, stride, padding) <- Seq(
    (1, 1, 1, 1, 1, 1, 0), (1, 3, 1, 3, 1, 1, 0),
    (2, 3, 1, 3, 1, 1, 0), (2, 3, 3, 4, 2, 1, 0),
    (3, 2, 5, 7, 3, 2, 1), (2, 3, 3, 3, 3, 1, 0))) {
    it should s"sequence Conv($ic,$oc,$h,$w,$k,$stride,$padding) across stalls and restarts" in {
      val taps = ic * k * k
      val plane = ((h + 2 * padding - k) / stride + 1) * ((w + 2 * padding - k) / stride + 1)
      val weights = Seq.tabulate(oc * taps)(i => BigInt(i % 19 - 9))
      val biases = Seq.tabulate(oc)(i => BigInt(i * 101 - 53))
      val wf = writeHex(weights, 8)
      val bf = writeHex(biases, 32)
      try {
        test(new ObservedConv(ic, oc, h, w, k, stride, padding, wf.toString, bf.toString))
          .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
            for (stalled <- Seq(false, true))
              exercise(dut.clock, dut.io, dut.reads, taps, oc, plane, true, weights, biases, stalled)
          }
      } finally { Files.deleteIfExists(wf); Files.deleteIfExists(bf) }
    }
  }

  for ((inputs, outputs) <- Seq((1, 1), (3, 1), (3, 5), (4, 3))) {
    it should s"sequence Linear($inputs,$outputs) across stalls and restarts" in {
      val weights = Seq.tabulate(inputs * outputs)(i => BigInt(i % 19 - 9))
      val biases = Seq.tabulate(outputs)(i => BigInt(i * 101 - 53))
      val wf = writeHex(weights, 8)
      val bf = writeHex(biases, 32)
      try {
        test(new ObservedLinear(inputs, outputs, wf.toString, bf.toString))
          .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
            for (stalled <- Seq(false, true))
              exercise(dut.clock, dut.io, dut.reads, inputs, outputs, 1, false, weights, biases, stalled)
          }
      } finally { Files.deleteIfExists(wf); Files.deleteIfExists(bf) }
    }
  }

  it should "cancel Linear parameter responses and pending final commits on reset" in {
    for ((inputs, outputs) <- Seq((1, 1), (3, 2))) {
      val weights = Seq.tabulate(inputs * outputs)(i => BigInt(i - 3))
      val biases = Seq.tabulate(outputs)(i => BigInt(101 * i - 53))
      val wf = writeHex(weights, 8)
      val bf = writeHex(biases, 32)
      try {
        test(new ObservedLinear(inputs, outputs, wf.toString, bf.toString))
          .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
            for (elapsed <- 0 to 2) {
              dut.io.in.valid.poke(true.B)
              dut.io.in.bits.data(0).poke((-128).S)
              dut.io.in.bits.laneValid(0).poke(true.B)
              dut.io.in.bits.first.poke(true.B)
              dut.io.in.bits.endGroup.poke((inputs == 1).B)
              dut.io.in.bits.last.poke((inputs == 1 && outputs == 1).B)
              dut.io.out.ready.poke(false.B)
              dut.io.in.ready.expect(true.B)
              dut.clock.step()
              dut.io.in.valid.poke(false.B)
              dut.clock.step(elapsed)
              dut.reset.poke(true.B)
              dut.clock.step()
              dut.reset.poke(false.B)
              for (_ <- 0 until 4) {
                dut.io.in.ready.expect(true.B)
                dut.io.out.valid.expect(false.B)
                dut.clock.step()
              }
              exercise(dut.clock, dut.io, dut.reads, inputs, outputs, 1, false, weights, biases, true)
            }
          }
      } finally { Files.deleteIfExists(wf); Files.deleteIfExists(bf) }
    }
  }
}
