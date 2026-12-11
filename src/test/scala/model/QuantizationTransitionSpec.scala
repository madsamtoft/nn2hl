package model

import chisel3._
import chiseltest._
import generator.{SchedulingPlan, ModelExecutor}
import java.nio.file.Files
import operators.Requantize
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils._

class QuantizationTransitionSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "explicit quantization transitions"

  for ((numerator, denominator, inputZero, outputZero) <- Seq((1, 2, 0, 0), (2, 1, 0, 5), (1, 1, 7, -3))) {
    it should s"round, saturate and hold signed results for $numerator/$denominator, zp $inputZero->$outputZero" in {
      val values = (-128 to 127).map(BigInt(_))
      val expected = values.map(x => clampSigned(divideRoundEven((x - inputZero) * numerator, denominator) + outputZero, 8))
      test(new Requantize(8, 8, numerator.toDouble / denominator, outputZero, inputZeroPoint = inputZero))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(false.B)
          dut.clock.step()
          var sent = 0
          var received = 0
          var cycles = 0
          while (received < values.size && cycles < 2000) {
            dut.io.in.valid.poke((sent < values.size).B)
            dut.io.in.bits.data(0).poke(values(sent min (values.size - 1)).S)
            dut.io.in.bits.laneValid(0).poke(true.B)
            dut.io.in.bits.last.poke((sent == values.size - 1).B)
            dut.io.out.ready.poke((cycles % 5 != 0).B)
            val inputFire = dut.io.in.valid.peek().litToBoolean && dut.io.in.ready.peek().litToBoolean
            val outputFire = dut.io.out.valid.peek().litToBoolean && dut.io.out.ready.peek().litToBoolean
            if (dut.io.out.valid.peek().litToBoolean) {
              dut.io.out.bits.data(0).expect(expected(received).S)
              dut.io.out.bits.last.expect((received == values.size - 1).B)
            }
            dut.clock.step()
            if (inputFire) sent += 1
            if (outputFire) received += 1
            cycles += 1
          }
          assert(received == values.size)
        }
    }
  }

  it should "load and execute ordered transitions around Flatten and Reshape, then restart" in {
    def format(tensor: String, scale: Double, zero: Int): String =
      s"""{"tensor":"$tensor","type":"int8","bits":8,"signed":true,"scale":$scale,"zero_point":$zero}"""
    val directory = Files.createTempDirectory("quantization-transition-")
    val path = directory.resolve("model.json")
    val json = s"""{
      "name":"transitions","source":"test","parameter_format":{"encoding":"twos_complement","values_per_line":1},
      "inputs":[{"name":"input","shape":[1,2,4],"type":"int8"}],
      "outputs":[{"name":"output","tensor":"output","shape":[1,2,4],"type":"int8"}],
      "parameters":{},"quantization":{"input":{"scale":1.0,"zero_point":5,"type":"int8"}},
      "nodes":[
        {"name":"flatten","type":"Flatten","input":"input","output":"flat","attributes":{"axis":1}},
        {"name":"q1","type":"Requantize","input":${format("flat", 1.0, 5)},
         "output":${format("q1", 2.0, -3)},"requantization":{"scale":0.5}},
        {"name":"reshape","type":"Reshape","input":"q1","output":"shaped","shape":[1,2,4],"attributes":{"allowzero":0}},
        {"name":"q2","type":"Requantize","input":${format("shaped", 2.0, -3)},
         "output":${format("output", 0.5, 7)},"requantization":{"scale":4.0}}
      ]} """
    try {
      Files.writeString(path, json)
      val model = ModelLoader.loadFrom(path)
      assert(model.nodes.collect { case q: RequantizeNode => q.inputZeroPoint } == Seq(5, -3))
      assert(SchedulingPlan.build(model).stages.size == 1)
      assert(SchedulingPlan.build(model, eliminateViews = false).stages.size == 4)
      test(new ModelExecutor(model, 1)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()
        for (_ <- 0 until 2) {
          val values = Seq(-128, -127, 3, 4, 5, 6, 126, 127).map(BigInt(_))
          val first = values.map(x => clampSigned(divideRoundEven(x - 5, 2) - 3, 8))
          val expected = first.map(x => clampSigned((x + 3) * 4 + 7, 8))
          sendTensor(dut.clock, dut.io.in, values)
          receiveTensor(dut.clock, dut.io.out, expected, 1000, "shape/quantization stages")
          dut.io.in.ready.expect(true.B)
        }
      }
    } finally {
      Files.deleteIfExists(path)
      Files.deleteIfExists(directory)
    }
  }
}
