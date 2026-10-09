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
}
