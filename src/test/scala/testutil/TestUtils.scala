package testutil

import chisel3._
import chiseltest._

import org.scalatest.Assertions.fail

import java.nio.file.{Files, Path, Paths}

import model._
import generator.ExecutionPlan
import interfaces.TensorStreamPort

object TestUtils {

  case class QuantizedFormat(bits: Int, signed: Boolean)

  case class TensorInfo(shape: Seq[Int], bits: Int, signed: Boolean)

  def tensorInfo(model: QuantizedModel, tensorName: String): TensorInfo = {
    model.inputs.find(_.name == tensorName) match {
      case Some(input) =>
        require(input.shape.nonEmpty && input.shape.head == 1, s"Expected batch size 1 for model input '$tensorName', got " + input.shape.mkString("[", ", ", "]"))
        val quantization = model.quantization.getOrElse(tensorName, throw new IllegalArgumentException(s"No quantization information for tensor '$tensorName'"))
        val (bits, signed) =
          quantization.dataType.toLowerCase match {
            case "int8"   => (8, true)
            case "uint8"  => (8, false)
            case "int16"  => (16, true)
            case "uint16" => (16, false)
            case "int32"  => (32, true)
            case "uint32" => (32, false)
            case other => throw new IllegalArgumentException(s"Unsupported quantized type '$other' for tensor '$tensorName'")
          }
        TensorInfo(input.shape.tail, bits, signed)

      case None =>
        val producer = model.nodes.find(_.outputTensor == tensorName).getOrElse(
          throw new IllegalArgumentException(s"No producer found for tensor '$tensorName' in model '${model.name}'")
        )
        nodeOutputInfo(model, producer)
    }
  }

  def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case other => throw new IllegalArgumentException(s"Unsupported tensor type: ${other.getClass.getSimpleName}")
    }

  def tensorTransferCount(elements: Int, lanes: Int): Int = {
    require(elements > 0, s"Tensor must contain at least one element, got $elements")
    require(lanes > 0, s"TensorTransfer must contain at least one lane, got $lanes")
    (elements + lanes - 1) / lanes
  }

  def pokeTensorTransfer(port: TensorStreamPort, values: Seq[BigInt], beat: Int): Unit = {
    val lanes = port.bits.data.length
    val beats = tensorTransferCount(values.length, lanes)
    require(beat >= 0 && beat < beats, s"TensorTransfer index $beat outside 0 until $beats")

    for (lane <- 0 until lanes) {
      val index = beat * lanes + lane
      val valid = index < values.length
      port.bits.laneValid(lane).poke(valid.B)
      port.bits.data(lane).poke(if (valid) values(index).S else 0.S)
    }

    port.bits.last.poke((beat == beats - 1).B)
  }

  def expectTensorTransfer(port: TensorStreamPort, expected: Seq[BigInt], beat: Int,
                           clue: String = ""): Unit = {
    val lanes = port.bits.data.length
    val beats = tensorTransferCount(expected.length, lanes)
    require(beat >= 0 && beat < beats, s"TensorTransfer index $beat outside 0 until $beats")

    for (lane <- 0 until lanes) {
      val index = beat * lanes + lane
      val valid = index < expected.length
      port.bits.laneValid(lane).expect(valid.B, s"$clue laneValid($lane), beat $beat")

      if (valid) {
        port.bits.data(lane).expect(expected(index).S, s"$clue output[$index], beat $beat")
      }
    }
    port.bits.last.expect((beat == beats - 1).B, s"$clue last, beat $beat")
  }

  /** Port state is evaluated only on failure, keeping ordinary transfer timing unchanged. */
  def tensorPortState(port: TensorStreamPort): String =
    s"valid=${port.valid.peek().litToBoolean} ready=${port.ready.peek().litToBoolean} " +
      s"last=${port.bits.last.peek().litToBoolean} " +
      s"laneValid=${port.bits.laneValid.map(_.peek().litToBoolean).mkString("[", ",", "]")} " +
      s"data=${port.bits.data.map(_.peek().litValue).mkString("[", ",", "]")}"

  /** Bounded loading; checking the budget adds no simulation clocks. */
  def sendTensor(clock: Clock, port: TensorStreamPort, values: Seq[BigInt],
                 maxCycles: Long = 1000000L, clue: String = ""): Long = {
    require(maxCycles > 0, s"Maximum cycle count must be positive, got $maxCycles")
    val beats = tensorTransferCount(values.length, port.bits.data.length)
    var cycles = 0L
    port.valid.poke(false.B)

    def step(accepted: Int): Unit = {
      if (cycles >= maxCycles) {
        fail(s"$clue phase=load cycles=$cycles limit=$maxCycles " +
          s"accepted_input_beats=$accepted/$beats accepted_output_beats=0 ${tensorPortState(port)}")
      }
      clock.step()
      cycles += 1
    }

    for (beat <- 0 until beats) {
      pokeTensorTransfer(port, values, beat)
      port.valid.poke(true.B)
      while (!port.ready.peek().litToBoolean) {
        step(beat)
      }
      step(beat)
      port.valid.poke(false.B)
    }
    cycles
  }

  def receiveTensor(clock: Clock, port: TensorStreamPort, expected: Seq[BigInt], maxCycles: Long,
                    clue: String = ""): Long = {
    require(maxCycles > 0, s"Maximum cycle count must be positive, got $maxCycles")

    val beats = tensorTransferCount(expected.length, port.bits.data.length)
    var cycles = 0L
    port.ready.poke(false.B)

    def step(accepted: Int): Unit = {
      if (cycles >= maxCycles) {
        fail(s"$clue phase=drain cycles=$cycles limit=$maxCycles " +
          s"accepted_output_beats=$accepted/$beats ${tensorPortState(port)}")
      }
      clock.step()
      cycles += 1
    }

    for (beat <- 0 until beats) {
      while (!port.valid.peek().litToBoolean) {
        step(beat)
      }

      expectTensorTransfer(port, expected, beat, clue)
      port.ready.poke(true.B)
      step(beat)
      port.ready.poke(false.B)
    }
    cycles
  }

  /** Transfers one tensor through a streaming node and returns the simulated clock cycles. */
  def transferTensor(clock: Clock, input: TensorStreamPort, output: TensorStreamPort,
                     values: Seq[BigInt], expected: Seq[BigInt], clue: String = ""): Long = {
    require(values.length == expected.length, s"Streaming transfer changes element count: ${values.length} != ${expected.length}")
    require(input.bits.data.length == output.bits.data.length, "Input and output TensorTransfer lane counts differ")

    val beats = tensorTransferCount(values.length, input.bits.data.length)
    val maxCycles = beats * 4L + 100L

    var inputBeat = 0
    var outputBeat = 0
    var cycles = 0L

    input.valid.poke(false.B)
    output.ready.poke(true.B)

    while (outputBeat < beats && cycles < maxCycles) {
      if (inputBeat < beats) {
        pokeTensorTransfer(input, values, inputBeat)
        input.valid.poke(true.B)
      } else {
        input.valid.poke(false.B)
      }

      val inputFire = input.valid.peek().litToBoolean && input.ready.peek().litToBoolean
      val outputFire = output.valid.peek().litToBoolean && output.ready.peek().litToBoolean

      if (outputFire) {
        expectTensorTransfer(output, expected, outputBeat, clue)
      }

      clock.step()
      cycles += 1

      if (inputFire) inputBeat += 1
      if (outputFire) outputBeat += 1
    }

    if (outputBeat != beats) {
      fail(s"$clue output produced $outputBeat of $beats beats within $maxCycles cycles")
    }

    input.valid.poke(false.B)
    output.ready.poke(false.B)
    cycles
  }

  def inputFormat(model: QuantizedModel): QuantizedFormat = {
    val info = tensorInfo(model, model.inputs.head.name)
    QuantizedFormat(info.bits, info.signed)
  }

  def outputFormat(model: QuantizedModel): QuantizedFormat = {
    val outputTensor = model.outputs.head.tensor.getOrElse(model.outputs.head.name)
    val info = tensorInfo(model, outputTensor)
    QuantizedFormat(info.bits, info.signed)
  }

  def isStreamingNode(node: ModelNode): Boolean =
    node match {
      case _: ReLUNode | _: RequantizeNode | _: TanhNode | _: FlattenNode | _: ReshapeNode => true
      case _ => false
    }

  def nodeInputInfo (model: QuantizedModel, node: ModelNode): TensorInfo =
    tensorInfo(model, node.inputTensor)

  def nodeOutputInfo(model: QuantizedModel, node: ModelNode): TensorInfo = {
    val input = nodeInputInfo(model, node)

    node match {
      case node: ConvNode => TensorInfo(node.outputShape, node.accumulator.bits, node.accumulator.signed)
      case _: ReLUNode => input
      case node: RequantizeNode => TensorInfo(input.shape, node.output.bits, node.output.signed)
      case node: FlattenNode => TensorInfo(node.outputShape, input.bits, input.signed)
      case node: LinearNode => TensorInfo(node.outputShape, node.accumulator.bits, node.accumulator.signed)
      case node: MaxPoolNode => TensorInfo(node.outputShape, node.output.bits, node.output.signed)
      case node: ReshapeNode => TensorInfo(node.outputShape, input.bits, input.signed)
      case node: SoftmaxNode => TensorInfo(node.outputShape, node.output.bits, node.output.signed)
      case node: TanhNode => TensorInfo(node.outputShape, node.output.bits, node.output.signed)
      case other => throw new IllegalArgumentException(s"Unsupported node type '${other.nodeType}'")
    }
  }

  def referenceSource: String = sys.props.getOrElse("referenceSource", "integer")

  def vectorDirectory(modelName: String, source: String = referenceSource): Path = {
    source match {
      case "integer" =>
        val generated = Paths.get("verification", "vectors", modelName)
        if (Files.isDirectory(generated)) generated else Paths.get("reference", "vectors", modelName)
      // Never fall back to integer vectors when ONNX references are missing.
      case "onnx" => Paths.get("verification", "vectors", "onnx", modelName)
      case other => throw new IllegalArgumentException(s"Unknown reference source: $other (expected integer or onnx)")
    }
  }

  def nodeVectorDirectory(modelName: String, node: ModelNode): Path = {
    val directoryName = node.name.replaceAll("[^A-Za-z0-9._-]+", "_").replaceAll("^_+|_+$", "")
    vectorDirectory(modelName).resolve("nodes").resolve(directoryName)
  }

  def watchdogCycleEstimate(model: QuantizedModel, node: ModelNode, parallelism: Int): Long = {
    // Conservative watchdog estimate, not a cycle-exact measurement. Memory
    // operators include request capture, response buffering and operand registration per read.
    val inputInfo = nodeInputInfo(model, node)
    val outputInfo = nodeOutputInfo(model, node)
    node match {
      case conv: ConvNode =>
        require(parallelism > 0, s"MAC count must be positive, got $parallelism")
        val inChannels = inputInfo.shape(0).toLong
        val totalOutputs = outputInfo.shape.product.toLong
        val kernelHeight = conv.attributes.kernelShape(0).toLong
        val kernelWidth = conv.attributes.kernelShape(1).toLong
        val macCycles = inChannels * kernelHeight * kernelWidth
        val outputBatches = (totalOutputs + parallelism - 1L) / parallelism
        outputBatches * ((parallelism + 5L) * macCycles + 2L)
      case linear: LinearNode =>
        require(parallelism > 0, s"MAC count must be positive, got $parallelism")
        val inFeatures = linear.weight.shape(1).toLong
        val outFeatures = linear.weight.shape(0).toLong
        val outputBatches = (outFeatures + parallelism - 1L) / parallelism
        outputBatches * (6L * inFeatures + 4L)
      case maxPool: MaxPoolNode =>
        val totalOutputs = outputInfo.shape.product.toLong
        val kernelElements = maxPool.attributes.kernelShape.product.toLong
        val outputBatches = (totalOutputs + parallelism - 1L) / parallelism
        outputBatches * ((parallelism + 5L) * kernelElements + 1L)
      case softmax: SoftmaxNode =>
        val elements = inputInfo.shape.product.toLong
        val axisSize = inputInfo.shape(softmax.attributes.axis).toLong
        val numGroups = elements / axisSize
        val axisBatches = (axisSize + parallelism - 1L) / parallelism
        val outputBatches = (elements + parallelism - 1L) / parallelism
        val maxCycles = numGroups * axisBatches * (parallelism + 5L)
        val expCycles = numGroups * axisBatches * (parallelism + 5L)
        val probabilityWidth = math.max(1, BigInt(math.round(1.0 / softmax.output.scale)).bitLength)
        val numeratorWidth = 25 + probabilityWidth // Softmax's default 24 fractional bits
        val emitCycles = outputBatches * (numeratorWidth + 8L)
        maxCycles + expCycles + emitCycles
      case _: RequantizeNode => 1L
        // Remaining operators are combinational
      case _ => 0L
    }
  }

  def timeoutCycles(model: QuantizedModel, node: ModelNode, parallelism: Int): Long = {
    val estimate = watchdogCycleEstimate(model, node, parallelism)
    if (estimate == 0) {
      1L
    } else {
      // 50% safety margin, with at least 100 extra cycles
      estimate + math.max(estimate / 2L, 100L)
    }
  }

  // Conservative scheduling bound, including bank conflicts, register drain and model I/O.
  def modelWatchdogCycleEstimate(model: QuantizedModel, parallelism: Int): Long = {
    val plan = ExecutionPlan.build(model)
    def beats(elements: Int): Long = (elements.toLong + parallelism - 1) / parallelism
    val work = model.nodes.map(node => watchdogCycleEstimate(model, node, parallelism)).sum
    val boundaries = plan.stages.map { stage =>
      val prefixRead = if (stage.hasMemoryOperator) 0L else 5L * beats(stage.input.elements)
      prefixRead + 2L * (stage.nodes.size + 1) + 3L * beats(stage.output.elements) + 2L
    }.sum
    work + boundaries + beats(plan.input.elements) + 5L * beats(plan.output.elements)
  }

  def timeoutModelCycles(model: QuantizedModel, parallelism: Int): Long = {
    val estimate = modelWatchdogCycleEstimate(model, parallelism)
    estimate + math.max(estimate / 2L, 100L)
  }

  /**
   * Returns an ideal projection from an actual P=1 simulation measurement.
   *
   * The test boundary cannot reliably identify serial setup, drain, or stage-transition
   * work. It therefore treats all measured cycles as parallelizable and uses integer
   * ceiling division. The result is informational; only P=1 is simulated.
   */
  def projectedCycles(measuredCycles: Long, parallelism: Int): Long = {
    require(measuredCycles >= 0, s"Measured cycle count must be non-negative, got $measuredCycles")
    require(parallelism > 0, s"Projection parallelism must be positive, got $parallelism")
    measuredCycles / parallelism + (if (measuredCycles % parallelism == 0) 0 else 1)
  }

  def formatCycleCount(measuredCycles: Long, parallelism: Int): String =
    s"Measured cycles: $measuredCycles (projected: ${projectedCycles(measuredCycles, parallelism)} at P=$parallelism)"

  def wrapSigned(value: BigInt, bits: Int): BigInt = {
    val modulus = BigInt(1) << bits
    val wrapped = ((value % modulus) + modulus) % modulus

    if (wrapped.testBit(bits - 1))
      wrapped - modulus
    else
      wrapped
  }

  def clampSigned(value: BigInt, width: Int): BigInt = {
    val minimum = -(BigInt(1) << (width - 1))
    val maximum = (BigInt(1) << (width - 1)) - 1

    value.max(minimum).min(maximum)
  }

  def divideRoundEven(numerator: BigInt, denominator: BigInt): BigInt = {
    require(denominator > 0, "Denominator must be positive")

    val magnitude = numerator.abs
    val quotient = magnitude / denominator
    val remainder = magnitude % denominator
    val twiceRemainder = remainder * 2

    val roundUp =
      twiceRemainder > denominator ||
        (twiceRemainder == denominator && quotient.testBit(0))

    val roundedMagnitude =
      if (roundUp) quotient + 1 else quotient

    if (numerator < 0) -roundedMagnitude else roundedMagnitude
  }
}
