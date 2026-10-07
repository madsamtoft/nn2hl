package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import interfaces.TensorStreamPort
import testutil.RandomTestUtils._
import testutil.TestUtils._

class RequantizeTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "Requantize"

  val repetitions = 200
  val randomConfigurations = 15

  // shape, inputWidth, outputWidth, scale, outputZeroPoint, parallelism
  val fixedConfigurations = Seq(
    (Seq(1),       32, 8, 0.003081979585335545,  0, 1),
    (Seq(10),      32, 8, 0.0002901242775900826, 0, 2),
    (Seq(2, 3),    32, 8, 0.01,                  0, 3),
    (Seq(2, 3, 4), 32, 8, 0.005,                 0, 4),
    (Seq(4, 4),    16, 8, 0.1,                   5, 5)
  )

  val configurations = fixedConfigurations ++ Seq.tabulate(randomConfigurations) { _ =>
    val dimensions = randomInt(1, 4)
    val shape = Seq.fill(dimensions)(randomInt(1, 4))
    val inputWidth = randomInt(8, 32)
    val outputWidth = randomInt(1, 6)
    val scale = randomDouble(0, 1)
    val outputZeroPoint = 0
    val parallelism = randomInt(1, 16)

    (shape, inputWidth, outputWidth, scale, outputZeroPoint, parallelism)
  }

  private val fractionalBits = sys.props.get("requantizeFractionalBits").map(_.toInt).getOrElse(32)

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

    val parallelism = in.bits.data.length
    val inputBeats = values.grouped(parallelism).toSeq
    val expectedBeats = expected.grouped(parallelism).toSeq

    var inputIndex = 0
    var outputIndex = 0
    var cycles = 0

    out.ready.poke(true.B)

    while (outputIndex < expectedBeats.length) {
      if (inputIndex < inputBeats.length) {
        val beat = inputBeats(inputIndex)

        in.valid.poke(true.B)
        in.bits.last.poke((inputIndex == inputBeats.length - 1).B)

        for (lane <- 0 until parallelism) {
          val active = lane < beat.length

          in.bits.data(lane).poke((if (active) beat(lane) else BigInt(0)).S)
          in.bits.laneValid(lane).poke(active.B)
        }
      } else {
        in.valid.poke(false.B)
      }

      val inputFire = in.valid.peek().litToBoolean && in.ready.peek().litToBoolean
      val outputFire = out.valid.peek().litToBoolean && out.ready.peek().litToBoolean

      if (outputFire) {
        val beat = expectedBeats(outputIndex)

        for (lane <- 0 until parallelism) {
          val active = lane < beat.length

          out.bits.laneValid(lane).expect(active.B, s"$context, laneValid[$lane]")

          if (active) {
            out.bits.data(lane).expect(beat(lane).S, s"$context, lane=$lane")
          }
        }

        out.bits.last.expect((outputIndex == expectedBeats.length - 1).B, s"$context, last")
      }

      clock.step()

      if (inputFire) {
        inputIndex += 1
      }

      if (outputFire) {
        outputIndex += 1
      }

      cycles += 1
      assert(cycles < inputBeats.length + expectedBeats.length + 100, s"Timeout: $context")
    }

    in.valid.poke(false.B)
    out.ready.poke(false.B)
  }

  for (((shape, inputWidth, outputWidth, scale, outputZeroPoint, parallelism), testIndex)
         <- configurations.zipWithIndex) {
    it should s"requantize shape ${shape.mkString("[", ", ", "]")} - test $testIndex" in {
      test(new Requantize(parallelism, inputWidth, outputWidth, scale, outputZeroPoint)).withAnnotations(testutil.SimulationBackend.select(Seq(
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
    val parallelism = 16
    val inputWidth = 8
    val outputWidth = 8
    val scale = 0.5
    val outputZeroPoint = 0

    test(new Requantize(parallelism, inputWidth, outputWidth, scale, outputZeroPoint)).withAnnotations(testutil.SimulationBackend.select(Seq(
      WriteVcdAnnotation,
      VerilatorBackendAnnotation
    ))) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      val minInput = -(BigInt(1) << (inputWidth - 1))
      val maxInput = (BigInt(1) << (inputWidth - 1)) - 1

      (minInput to maxInput).toSeq.grouped(parallelism).foreach { values =>
        val expected = values.map(reference(_, outputWidth, scale, outputZeroPoint))

        transferTensorPipelined(dut.clock, dut.io.in, dut.io.out, values, expected, s"exhaustive scale=$scale")
      }
    }
  }
}