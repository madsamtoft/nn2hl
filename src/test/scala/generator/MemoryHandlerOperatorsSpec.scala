package model
import chisel3._
import chiseltest._
import generator.{SchedulingPlan, ModelExecutor}
import model._

import java.nio.file.Files
import org.scalatest.flatspec.AnyFlatSpec
import testutil.RandomTestUtils.writeHex
import testutil.TestUtils.{receiveTensor, sendTensor}

class MemoryHandlerOperatorsSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "shared memory handler with linear and softmax"

  it should "route repeated linear reductions and multi-pass softmax through the same handler" in {
    val weights = Vector[BigInt](1, 0, 0, 0, 1, 0)
    val biases = Vector[BigInt](0, 0)
    val weightFile = writeHex(weights, 8)
    val biasFile = writeHex(biases, 32)
    try {
      val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
      val linear = LinearNode("linear", q,
        ParameterSpec("w", weightFile.toString, Seq(2, 3), 6, "int8", 8, true, 1.0, 0),
        ParameterSpec("b", biasFile.toString, Seq(2), 2, "int32", 32, true, 1.0, 0),
        AccumulatorSpec("int32", 32, true, 1.0), "sums", Seq(2), LinearAttributes(1.0, 1.0, 1))
      val requant = RequantizeNode("requant", "sums", q.copy(tensor = "scaled"), RequantizationParams(1.0))
      val softmax = SoftmaxNode("softmax", q.copy(tensor = "scaled"),
        q.copy(tensor = "probability", scale = 1.0 / 127.0), Seq(2), SoftmaxAttributes(0))
      val positive = ReLUNode("positive", "probability", "positive")
      val tail = RequantizeNode("tail", "positive", q.copy(tensor = "output"), RequantizationParams(0.5))
      val parameters = Map(
        "w" -> ParameterData("w", weightFile, Seq(2, 3), 8, true, 1.0, 0, weights),
        "b" -> ParameterData("b", biasFile, Seq(2), 32, true, 1.0, 0, biases))
      def fixture(nodes: Seq[ModelNode], output: String, bits: Int): QuantizedModel =
        new QuantizedModel("shared_handler_fixture", "test", ParameterFormat("twos_complement", 1),
          Seq(ModelPort("input", Seq(1, 3), "int8", None)),
          Seq(ModelPort("output", Seq(1, 2), s"int$bits", Some(output))), nodes,
          Map("input" -> QuantizationParams(1.0, 0, "int8")), parameters)
      // First verify the linear result independently, then its multi-pass consumer.
      for (withSoftmax <- Seq(false, true); p <- Seq(1, 2, 4)) {
        val model = if (withSoftmax) fixture(Seq(linear, requant, softmax, positive, tail), "output", 8)
                    else fixture(Seq(linear), "sums", 32)
        if (withSoftmax) assert(SchedulingPlan.build(model).stages.map(_.nodes.size) == Vector(2, 3))
        test(new ModelExecutor(model, p)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation, VerilatorBackendAnnotation))) { dut =>
          dut.clock.setTimeout(0)
          dut.io.in.valid.poke(false.B)
          dut.io.out.ready.poke(false.B)
          dut.clock.step()
          for (run <- 0 until 2) {
            val input = if (withSoftmax) Seq[BigInt](2 + run, 2 + run, 3 + run)
                        else Seq[BigInt](-3 + run, 7 + run, 4)
            val expected = if (withSoftmax) Seq[BigInt](32, 32) else input.take(2)
            sendTensor(dut.clock, dut.io.in, input)
            receiveTensor(dut.clock, dut.io.out, expected, 5000L, "Shared handler operator routing")
            if (p == 1) dut.io.in.ready.expect(true.B)
            dut.clock.step(3)
          }
        }
      }
    } finally {
      Files.deleteIfExists(weightFile)
      Files.deleteIfExists(biasFile)
    }
  }
}
