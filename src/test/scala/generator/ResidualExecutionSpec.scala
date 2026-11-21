package model

import chisel3._
import chiseltest._
import config.NumericalPrecision
import generator.{ExecutionPlan, ExecutionStage, ModelExecutor}
import java.nio.file.{Files, Paths}
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils.{clampSigned, divideRoundEven, sendTensor}

class ResidualExecutionSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "scalar residual execution"

  private val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
  private def fixture(nodes: Seq[ModelNode], input: Seq[Int], output: Seq[Int],
                      parameters: Map[String, ParameterData] = Map.empty): QuantizedModel =
    new QuantizedModel("residual", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", 1 +: input, "int8", None)),
      Seq(ModelPort("output", 1 +: output, "int8", Some(nodes.last.outputTensor))), nodes,
      Map("input" -> QuantizationParams(1.0, 0, "int8")), parameters)

  private def check(model: QuantizedModel, input: Seq[BigInt], expected: Seq[BigInt], chain: Boolean): Unit = {
    val plan = ExecutionPlan.build(model, chainOperators = chain)
    test(new ModelExecutor(model, 1, chainOperators = chain))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      for (_ <- 0 until 2) {
        sendTensor(dut.clock, dut.io.in, input)
        var sourceIsB = false
        var finished = Vector.empty[Int]
        var received = 0
        var cycles = 0
        while (received < expected.size && cycles < 10000) {
          dut.io.status.sourceIsB.expect(sourceIsB.B)
          if (dut.io.status.stageFinished.peek().litToBoolean) {
            val index = dut.io.status.stage.peek().litValue.toInt
            finished :+= index
            if (!plan.stages(index).skipOnly) sourceIsB = !sourceIsB
          }
          val ready = cycles % 4 == 0
          dut.io.out.ready.poke(ready.B)
          if (dut.io.out.valid.peek().litToBoolean) {
            dut.io.out.bits.data(0).expect(expected(received).S)
            dut.io.out.bits.laneValid(0).expect(true.B)
            dut.io.out.bits.last.expect((received == expected.size - 1).B)
            assert(finished == plan.stages.indices)
            if (ready) received += 1
          }
          dut.clock.step()
          cycles += 1
        }
        assert(received == expected.size)
        dut.io.out.ready.poke(false.B)
        dut.io.in.ready.expect(true.B)
      }
    }
  }

  it should "import both operand specs and fused activation and execute a swapped identity residual" in {
    def format(tensor: String, scale: Double, zero: Int): String =
      s"""{"tensor":"$tensor","type":"int8","bits":8,"signed":true,"scale":$scale,"zero_point":$zero}"""
    val directory = Files.createTempDirectory("residual-import-")
    val path = directory.resolve("model.json")
    val json = s"""{
      "name":"residual","source":"test","parameter_format":{"encoding":"twos_complement","values_per_line":1},
      "inputs":[{"name":"input","shape":[1,8],"type":"int8"}],
      "outputs":[{"name":"output","tensor":"sum","shape":[1,8],"type":"int8"}],
      "parameters":{},"quantization":{"input":{"scale":0.5,"zero_point":0,"type":"int8"}},
      "nodes":[
        {"name":"save","type":"Requantize","input":${format("input", .5, 0)},
         "output":${format("skip", .5, 0)},"requantization":{"scale":1.0}},
        {"name":"main","type":"Requantize","input":${format("skip", .5, 0)},
         "output":${format("main", 1.5, -2)},"requantization":{"scale":0.5}},
        {"name":"/Add","type":"Add","inputs":[${format("skip", .5, 0)},${format("main", 1.5, -2)}],
         "output":${format("sum", 1.0, -5)},"activation":"relu"}
      ]}"""
    try {
      Files.writeString(path, json)
      val model = ModelLoader.loadFrom(path)
      val imported = model.nodes.last.asInstanceOf[AddNode]
      assert(imported.input1.tensor == "skip" && imported.input1.scale == .5)
      assert(imported.input2.tensor == "main" && imported.input2.zeroPoint == -2)
      assert(imported.activation.contains("relu"))
      val routed = ExecutionPlan.build(model).stages.last.head.node.asInstanceOf[AddNode]
      assert(routed.input1 == imported.input2 && routed.input2 == imported.input1)
      val values = Seq(-128, -127, -3, -1, 0, 1, 126, 127).map(BigInt(_))
      val expected = values.map { x =>
        val main = clampSigned(divideRoundEven(x, 2) - 2, 8)
        clampSigned((divideRoundEven((main + 2) * 3 + x, 2) - 5).max(-5), 8)
      }
      check(model, values, expected, chain = true)
      Files.writeString(path, json.replace("\"activation\":\"relu\"", "\"activation\":\"sigmoid\""))
      assert(intercept[IllegalArgumentException](ModelLoader.loadFrom(path)).getMessage.contains("unsupported Add activation"))
      val addStart = json.indexOf("{\"name\":\"/Add\"")
      Files.writeString(path, json.take(addStart) + json.drop(addStart).replace("\"signed\":true", "\"signed\":false"))
      assert(intercept[IllegalArgumentException](ModelLoader.loadFrom(path)).getMessage.contains("signed INT8/16/32"))
      val reshape = """{"name":"reshape","type":"Reshape","input":"main","output":"shaped",
        "shape":[1,2,4],"attributes":{"allowzero":0}},"""
      Files.writeString(path, json.take(addStart) + reshape +
        json.drop(addStart).replace("\"tensor\":\"main\"", "\"tensor\":\"shaped\""))
      assert(intercept[IllegalArgumentException](ModelLoader.loadFrom(path)).getMessage.contains("Add operands must have equal shapes"))
    } finally {
      Files.deleteIfExists(path)
      Files.deleteIfExists(directory)
    }
  }

  for (chain <- Seq(false, true)) {
    it should s"commit a quantized projection to Skip and retain the A/B source with chaining=$chain" in {
      val base = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))
      val conv = base.nodes.collectFirst { case n: ConvNode => n }.get
      val shape = Seq(2, 3, 3)
      def branch(name: String): Seq[ModelNode] = Seq(
        conv.copy(name = name, output = s"${name}_acc"),
        ReLUNode(s"$name/relu", s"${name}_acc", s"${name}_positive"),
        RequantizeNode(s"$name/requantize", s"${name}_positive", q.copy(tensor = name), RequantizationParams(1.0 / 16)))
      val node = AddNode("add", q.copy(tensor = "main"), q.copy(tensor = "projection"), q.copy(tensor = "sum"), shape)
      val model = fixture(branch("projection") ++ branch("main") :+ node, Seq(1, 4, 4), shape, base.parameters)
      val plan = ExecutionPlan.build(model, chainOperators = chain)
      assert(plan.stages.head.skipOnly && plan.stages.head.saveToSkip)
      assert(plan.stages.head.nodes.last.node.outputTensor == node.input2.tensor)
      assert(plan.stages.head.nodes.last.node.isInstanceOf[RequantizeNode])
      assert(plan.stages(1).inputStorage == plan.stages.head.inputStorage)
      val input = (1 to 16).map(BigInt(_))
      val convValues = for (channel <- 1 to 2; row <- 0 until 3; col <- 0 until 3) yield {
        val sum = Seq(0, 1, 4, 5).map(offset => input(row * 4 + col + offset)).sum * channel
        divideRoundEven(sum, 16)
      }
      check(model, input, convValues.map(_ * 2), chain)
    }
  }

  it should "complete Add only when the final output write is accepted" in {
    val node = AddNode("add", q.copy(tensor = "main"), q.copy(tensor = "skip"), q.copy(tensor = "sum"), Seq(2))
    val model = fixture(Seq(RequantizeNode("save", "input", q.copy(tensor = "skip"), RequantizationParams(1)),
      RequantizeNode("main", "skip", q.copy(tensor = "main"), RequantizationParams(1)), node), Seq(2), Seq(2))
    val stage = ExecutionPlan.build(model).stages.last
    test(new ExecutionStage(model, stage, 1, NumericalPrecision.Default))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.io.control.start.poke(true.B)
      dut.clock.step()
      dut.io.control.start.poke(false.B)
      for (i <- 0 until 2) {
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.data(0).poke((i + 1).S)
        dut.skipData.get.poke((i + 10).S)
        dut.io.in.bits.laneValid(0).poke(true.B)
        dut.io.in.bits.first.poke((i == 0).B)
        dut.io.in.bits.endGroup.poke((i == 1).B)
        dut.io.in.bits.last.poke((i == 1).B)
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
        dut.io.in.valid.poke(false.B)
        for (_ <- 0 until 3) {
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.data(0).expect((2 * i + 11).S)
          dut.io.out.bits.last.expect((i == 1).B)
          dut.io.control.done.expect(false.B)
          dut.io.control.busy.expect(true.B)
          dut.clock.step()
        }
        dut.io.out.ready.poke(true.B)
        dut.io.control.done.expect((i == 1).B)
        dut.clock.step()
        dut.io.out.ready.poke(false.B)
      }
      dut.io.control.busy.expect(false.B)
    }
  }

  it should "reject residual execution on the banked path" in {
    val nodes = Seq(RequantizeNode("save", "input", q.copy(tensor = "skip"), RequantizationParams(1)),
      RequantizeNode("main", "skip", q.copy(tensor = "main"), RequantizationParams(1)),
      AddNode("add", q.copy(tensor = "main"), q.copy(tensor = "skip"), q.copy(tensor = "sum"), Seq(2)))
    val error = intercept[IllegalArgumentException] {
      (new chisel3.stage.ChiselStage).emitChirrtl(new ModelExecutor(fixture(nodes, Seq(2), Seq(2)), 2))
    }
    assert(error.getMessage.contains("Residual plans are unsupported on the banked path; use P=1"))
  }
}
