package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import config.NumericalPrecision
import interfaces.TensorStreamPort
import testutil.RandomTestUtils._
import testutil.TestUtils._

class RequantizeTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Requantize"

  val repetitions = 200
  val randomConfigurations = 15

  // shape, inputWidth, outputWidth, scale, outputZeroPoint
  val fixedConfigurations = Seq(
    (Seq(1),       32, 8, 0.003081979585335545,  0),
    (Seq(10),      32, 8, 0.0002901242775900826, 0),
    (Seq(2, 3),    32, 8, 0.01,                  0),
    (Seq(2, 3, 4), 32, 8, 0.005,                 0),
    (Seq(4, 4),    16, 8, 0.1,                   5)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val dimensions = randomInt(1, 4)
    val shape = Seq.fill(dimensions)(randomInt(1, 4))
    val inputWidth = randomInt(8, 32)
    val outputWidth = randomInt(1, 6)
    val scale = randomDouble(0, 1)
    val outputZeroPoint = 0
    (shape, inputWidth, outputWidth, scale, outputZeroPoint)
  }

  private val fractionalBits = NumericalPrecision.fromSystemProperties.requantizeFractionalBits

  private def reference(value: BigInt, outputWidth: Int, scale: Double, outputZeroPoint: Int): BigInt = {
    val fixedOne = BigInt(1) << fractionalBits
    val fixedScale = BigInt(Math.round(scale * fixedOne.toDouble))
    val product = value * fixedScale
    val rounded = divideRoundEven(product, fixedOne)
    val shifted = rounded + outputZeroPoint
    val minValue = -(BigInt(1) << (outputWidth - 1))
    val maxValue = (BigInt(1) << (outputWidth - 1)) - 1
    shifted.max(minValue).min(maxValue)
  }

  private def transferTensorPipelined(
                                       clock: Clock,
                                       in: TensorStreamPort,
                                       out: TensorStreamPort,
                                       values: Seq[BigInt],
                                       expected: Seq[BigInt],
                                       context: String
                                     ): Unit = {
    require(values.length == expected.length)

    var inputIndex = 0
    var outputIndex = 0
    var cycles = 0

    out.ready.poke(true.B)

    while (outputIndex < expected.length) {
      if (inputIndex < values.length) {
        in.valid.poke(true.B)
        in.bits.last.poke((inputIndex == values.length - 1).B)
        in.bits.data(0).poke(values(inputIndex).S)
        in.bits.laneValid(0).poke(true.B)
      } else {
        in.valid.poke(false.B)
      }

      val inputFire = in.valid.peek().litToBoolean && in.ready.peek().litToBoolean
      val outputFire = out.valid.peek().litToBoolean && out.ready.peek().litToBoolean

      if (outputFire) {
        out.bits.laneValid(0).expect(true.B, s"$context, lane valid")
        out.bits.data(0).expect(expected(outputIndex).S, s"$context, value")
        out.bits.last.expect((outputIndex == expected.length - 1).B, s"$context, last")
      }

      clock.step()

      if (inputFire) {
        inputIndex += 1
      }

      if (outputFire) {
        outputIndex += 1
      }

      cycles += 1
      assert(cycles < values.length + expected.length + 100, s"Timeout: $context")
    }

    in.valid.poke(false.B)
    out.ready.poke(false.B)
  }

  for (((shape, inputWidth, outputWidth, scale, outputZeroPoint), testIndex)
         <- configurations.zipWithIndex) {
    it should s"requantize shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new Requantize(inputWidth, outputWidth, scale, outputZeroPoint, fractionalBits)).withAnnotations(testutil.SimulationBackend.select(Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      ))) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()

        val minInput = -(BigInt(1) << (inputWidth - 1))
        val maxInput = (BigInt(1) << (inputWidth - 1)) - 1

        val edgeValues = Seq(
          minInput, minInput + 1, BigInt(-1000000), BigInt(-10000), BigInt(-1000), BigInt(-100),
          BigInt(-10), BigInt(-2), BigInt(-1), BigInt(0), BigInt(1), BigInt(2), BigInt(10),
          BigInt(100), BigInt(1000), BigInt(10000), BigInt(1000000), maxInput - 1, maxInput
        ).filter(value => value >= minInput && value <= maxInput)

        for (value <- edgeValues) {
          val values = Seq.fill(shape.product)(value)
          val expected = values.map(reference(_, outputWidth, scale, outputZeroPoint))
          transferTensorPipelined(dut.clock, dut.io.in, dut.io.out, values, expected, s"input=$value, scale=$scale")
        }

        for (_ <- 0 until repetitions) {
          val values = Seq.fill(shape.product)(randomSigned(inputWidth))
          val expected = values.map(reference(_, outputWidth, scale, outputZeroPoint))
          transferTensorPipelined(dut.clock, dut.io.in, dut.io.out, values, expected, s"scale=$scale, outputZeroPoint=$outputZeroPoint")
        }
      }
    }
  }

  it should "exhaustively requantize all signed 8-bit input values" in {
    val inputWidth = 8
    val outputWidth = 8
    val scale = 0.5
    val outputZeroPoint = 0

    test(new Requantize(inputWidth, outputWidth, scale, outputZeroPoint, fractionalBits)).withAnnotations(testutil.SimulationBackend.select(Seq(
      WriteVcdAnnotation,
      VerilatorBackendAnnotation
    ))) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      val minInput = -(BigInt(1) << (inputWidth - 1))
      val maxInput = (BigInt(1) << (inputWidth - 1)) - 1

      (minInput to maxInput).toSeq.grouped(1).foreach { values =>
        val expected = values.map(reference(_, outputWidth, scale, outputZeroPoint))

        transferTensorPipelined(dut.clock, dut.io.in, dut.io.out, values, expected, s"exhaustive scale=$scale")
      }
    }
  }

  it should "retain data and tensor metadata through output stalls" in {
    val inputWidth = 32
    val outputWidth = 8
    val scale = 0.003081979585335545
    val outputZeroPoint = 0
    val values = Seq(BigInt(-1000000), BigInt(-1), BigInt(0), BigInt(1), BigInt(1000000))
    val expected = values.map(reference(_, outputWidth, scale, outputZeroPoint))

    test(new Requantize(inputWidth, outputWidth, scale, outputZeroPoint, fractionalBits)).withAnnotations(
      testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      var inputIndex = 0
      var outputIndex = 0
      var cycle = 0
      var held: Option[(BigInt, Boolean)] = None

      while (outputIndex < expected.length) {
        val ready = cycle % 4 != 1 && cycle % 7 != 3
        dut.io.out.ready.poke(ready.B)
        if (inputIndex < values.length) {
          dut.io.in.valid.poke(true.B)
          dut.io.in.bits.data(0).poke(values(inputIndex).S)
          dut.io.in.bits.laneValid(0).poke(true.B)
          dut.io.in.bits.last.poke((inputIndex == values.length - 1).B)
        } else {
          dut.io.in.valid.poke(false.B)
        }

        val outValid = dut.io.out.valid.peek().litToBoolean
        val outFire = outValid && ready
        held.foreach { case (value, last) =>
          dut.io.out.valid.expect(true.B, "valid was withdrawn during a stall")
          dut.io.out.bits.data(0).expect(value.S, "data changed during a stall")
          dut.io.out.bits.last.expect(last.B, "last changed during a stall")
        }
        if (outValid) {
          dut.io.out.bits.laneValid(0).expect(true.B)
          dut.io.out.bits.data(0).expect(expected(outputIndex).S)
          dut.io.out.bits.last.expect((outputIndex == expected.length - 1).B)
        }

        val inFire = inputIndex < values.length && dut.io.in.ready.peek().litToBoolean
        held = if (outValid && !ready) Some((dut.io.out.bits.data(0).peek().litValue,
          dut.io.out.bits.last.peek().litToBoolean)) else None
        dut.clock.step()
        if (inFire) { inputIndex += 1 }
        if (outFire) { outputIndex += 1 }
        cycle += 1
        assert(cycle < 100, "Timed out while draining stalled Requantize output")
      }
    }
  }

  it should "preserve two elastic stages through fill, stalls, drain and reset" in {
    test(new Requantize(8, 8, 1.5, -3, fractionalBits = 2, inputZeroPoint = 5))
      .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
        type Packet = (Int, Boolean)
        def quantize(value: Int): BigInt =
          clampSigned(divideRoundEven((BigInt(value) - 5) * 3, 2) - 3, 8)

        // Expectations describe the external cycle contract, independent of registers/hierarchy.
        def tick(input: Option[Packet], ready: Boolean, inputReady: Boolean, output: Option[Packet]): Unit = {
          dut.io.in.valid.poke(input.nonEmpty.B)
          dut.io.in.bits.data(0).poke(input.map(_._1).getOrElse(0).S)
          dut.io.in.bits.laneValid(0).poke(true.B)
          dut.io.in.bits.last.poke(input.exists(_._2).B)
          dut.io.out.ready.poke(ready.B)
          dut.io.in.ready.expect(inputReady.B)
          dut.io.out.valid.expect(output.nonEmpty.B)
          output.foreach { case (value, last) =>
            dut.io.out.bits.data(0).expect(quantize(value).S)
            dut.io.out.bits.laneValid(0).expect(true.B)
            dut.io.out.bits.last.expect(last.B)
          }
          dut.clock.step()
        }

        def resetPipeline(): Unit = {
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(false.B)
          dut.reset.poke(true.B)
          dut.clock.step()
          dut.reset.poke(false.B)
          dut.io.out.valid.expect(false.B)
          dut.io.in.ready.expect(true.B)
        }

        resetPipeline()
        tick(None, false, true, None)
        tick(Some((4, false)), false, true, None) // First input transfer (E0).
        tick(Some((6, true)), false, true, None) // First arithmetic capture (E1).
        for (_ <- 0 until 4) {
          tick(Some((-128, true)), false, false, Some((4, false))) // Full: exactly two packets.
        }
        tick(Some((-128, true)), true, true, Some((4, false))) // Drain/advance/refill together.
        tick(Some((127, false)), true, true, Some((6, true)))
        tick(None, true, true, Some((-128, true)))
        tick(None, true, true, Some((127, false)))
        tick(None, true, true, None)

        // A single-packet tensor and input bubbles retain the E0/E1/E2 timing contract.
        tick(Some((5, true)), true, true, None)
        tick(None, true, true, None)
        tick(None, false, true, Some((5, true)))
        tick(None, false, true, Some((5, true)))
        tick(None, true, true, Some((5, true)))
        tick(None, true, true, None)

        val stream = Vector.tabulate(12)(i => (i - 6, i % 3 == 2))
        for (cycle <- 0 until stream.size + 2) {
          tick(stream.lift(cycle), true, true, stream.lift(cycle - 2))
        }
        tick(None, true, true, None)

        // Reset cancels both occupied slots, including a stalled final packet.
        tick(Some((127, true)), false, true, None)
        tick(Some((-128, true)), false, true, None)
        tick(None, false, false, Some((127, true)))
        resetPipeline()
        tick(None, true, true, None)
        tick(Some((7, true)), true, true, None)
        tick(None, true, true, None)
        tick(None, true, true, Some((7, true)))
        tick(None, true, true, None)
      }
  }

  it should "preserve signed values when shared requantization swaps multiplier operands" in {
    val formats = Seq(RequantizeFormat(32, 32, 3.0 / 1024, 0, 0), RequantizeFormat(8, 8, 1.5, 0, 0))
    test(new SharedRequantize(formats, 32)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      for (index <- Seq(0, 1, 0)) {
        dut.io.in.valid.poke(false.B)
        dut.launch.get.zipWithIndex.foreach { case (bit, i) => bit.poke((i == index).B) }
        dut.clock.step()
        dut.launch.get.foreach(_.poke(false.B))
        val values = (if (index == 0) Seq(Int.MinValue, -1536, -512, 512, 1536, Int.MaxValue)
                      else -128 to 127).map(BigInt(_))
        val expected = values.map(x => clampSigned(divideRoundEven(x * 3, if (index == 0) 1024 else 2),
          formats(index).outputWidth))
        transferTensorPipelined(dut.clock, dut.io.in, dut.io.out, values, expected, s"format $index")
      }
    }
  }

  it should "hold shared requantization packets and switch formats only after drain or reset" in {
    val formats = Seq(RequantizeFormat(32, 8, 0.5, -3, 5), RequantizeFormat(8, 16, 1.5, 7, -128))
    test(new SharedRequantize(formats, 32)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      def launch(index: Int): Unit = {
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.io.out.valid.expect(false.B)
        dut.launch.get.zipWithIndex.foreach { case (bit, i) => bit.poke((i == index).B) }
        dut.clock.step()
        dut.launch.get.foreach(_.poke(false.B))
      }
      def offer(x: Int, last: Boolean): Unit = {
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.data(0).poke(x.S)
        dut.io.in.bits.laneValid(0).poke(true.B)
        dut.io.in.bits.last.poke(last.B)
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
      }
      launch(0)
      offer(Int.MinValue, false)
      offer(Int.MaxValue, true)
      dut.io.in.ready.expect(false.B)
      dut.io.out.valid.expect(true.B)
      dut.reset.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)

      for (index <- Seq(1, 0, 1)) {
        launch(index)
        val f = formats(index)
        val values = Seq(-128, -127, -3, -2, 0, 1, 2, 4, 6, 8, 127) ++
          (if (index == 0) Seq(Int.MinValue, Int.MaxValue) else Seq.empty)
        val expected = values.map(x => clampSigned(divideRoundEven(
          (BigInt(x) - f.inputZeroPoint) * (if (index == 0) 1 else 3), 2) + f.outputZeroPoint, f.outputWidth))
        var sent = 0
        var received = 0
        for (cycle <- 0 until values.size + 5) {
          val ready = cycle < 2 || cycle >= 5
          dut.io.out.ready.poke(ready.B)
          dut.io.out.valid.expect((cycle >= 2).B)
          if (cycle >= 2) {
            dut.io.out.bits.data(0).expect(expected(received).S)
            dut.io.out.bits.last.expect((received == values.size - 1).B)
            dut.io.out.bits.laneValid(0).expect(true.B)
            if (ready) received += 1
          }
          dut.io.in.ready.expect(ready.B)
          if (sent < values.size) {
            dut.io.in.valid.poke(true.B)
            dut.io.in.bits.data(0).poke(values(sent).S)
            dut.io.in.bits.last.poke((sent == values.size - 1).B)
            dut.io.in.bits.laneValid(0).poke(true.B)
            if (ready) sent += 1
          } else dut.io.in.valid.poke(false.B)
          dut.clock.step()
        }
        assert(received == values.size)
        dut.io.out.valid.expect(false.B)
      }
    }
  }

  // Exact binary scales give an independent integer oracle, including F=2,
  // signed half ties, both clamp limits, centering growth and widened outputs.
  for ((numerator, denominator, inputZero, outputZero, outputWidth, bits) <- Seq(
    (1, 4, 5, -3, 8, 2),
    (3, 2, -7, 5, 8, 2),
    (5, 4, 127, -128, 16, 2),
    (3, 8, -128, 127, 8, 8)
  )) {
    it should s"round centered signed inputs at F=$bits, scale=$numerator/$denominator, zp=$inputZero->$outputZero, width=$outputWidth" in {
      val values = (-128 to 127).map(BigInt(_))
      val expected = values.map(x => clampSigned(
        divideRoundEven((x - inputZero) * numerator, denominator) + outputZero, outputWidth))
      test(new Requantize(8, outputWidth, numerator.toDouble / denominator, outputZero, bits, inputZero))
        .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(false.B)
          dut.clock.step()
          var sent = 0
          var received = 0
          var cycle = 0
          while (received < values.size && cycle < 1000) {
            dut.io.in.valid.poke((sent < values.size).B)
            dut.io.in.bits.data(0).poke(values(sent min (values.size - 1)).S)
            dut.io.in.bits.laneValid(0).poke(true.B)
            dut.io.in.bits.last.poke((sent % 7 == 6 || sent == values.size - 1).B)
            dut.io.out.ready.poke((cycle % 5 >= 2).B)
            val inputFire = dut.io.in.valid.peek().litToBoolean && dut.io.in.ready.peek().litToBoolean
            val outputFire = dut.io.out.valid.peek().litToBoolean && dut.io.out.ready.peek().litToBoolean
            if (dut.io.out.valid.peek().litToBoolean) {
              dut.io.out.bits.data(0).expect(expected(received).S)
              dut.io.out.bits.laneValid(0).expect(true.B)
              dut.io.out.bits.last.expect((received % 7 == 6 || received == values.size - 1).B)
            }
            dut.clock.step()
            if (inputFire) sent += 1
            if (outputFire) received += 1
            cycle += 1
          }
          assert(received == values.size, "Timed out draining centered signed inputs")
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(true.B)
          dut.io.out.valid.expect(false.B)
        }
    }
  }
}
