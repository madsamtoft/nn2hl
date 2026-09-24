package testHelper

import chisel3._
import chisel3.util.DecoupledIO
import chiseltest._

import org.scalatest.Assertions.fail

import java.nio.file.{Path, Paths}

import model._
import memory.TensorTransfer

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

  def pokeElements(data: Data, values: Seq[BigInt]): Unit = {
    val elements = getElements(data)
    require(elements.length == values.length, s"Expected ${elements.length} values, got ${values.length}")
    elements.zip(values).foreach { case (element, value) => element.poke(value.S) }
  }

  def expectElements(data: Data, values: Seq[BigInt], clue: String = ""): Unit = {
    val elements = getElements(data)
    require(elements.length == values.length, s"Expected ${elements.length} values, got ${values.length}")

    val mismatches = elements.zip(values).zipWithIndex.flatMap {
      case ((element, expected), index) =>
        val actual = element.peek().litValue
        if (actual != expected)
          Some((index, actual, expected))
        else
          None
    }

    if (mismatches.nonEmpty) {
      val maxDisplayed = 20
      val details = mismatches.take(maxDisplayed).map { case (index, actual, expected) =>
        s"output[$index]: actual=$actual, expected=$expected"
      }.mkString("\n")

      val remaining = mismatches.length - maxDisplayed

      val extra = if (remaining > 0)
        s"\n... and $remaining more mismatches"
      else
        ""

      fail(
        s"""$clue
           |${mismatches.length}/${values.length} elements mismatched:
           |$details$extra""".stripMargin
      )
    }
  }

  def tensorTransferCount(elements: Int, lanes: Int): Int = {
    require(elements > 0, s"Tensor must contain at least one element, got $elements")
    require(lanes > 0, s"TensorTransfer must contain at least one lane, got $lanes")
    (elements + lanes - 1) / lanes
  }

  def pokeTensorTransfer(port: DecoupledIO[TensorTransfer], values: Seq[BigInt], beat: Int): Unit = {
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

  def expectTensorTransfer(port: DecoupledIO[TensorTransfer], expected: Seq[BigInt], beat: Int,
                       clue: String = "", tolerance: BigInt = 0): Unit = {
    require(tolerance >= 0, s"Tolerance must be non-negative, got $tolerance")
    val lanes = port.bits.data.length
    val beats = tensorTransferCount(expected.length, lanes)
    require(beat >= 0 && beat < beats, s"TensorTransfer index $beat outside 0 until $beats")

    for (lane <- 0 until lanes) {
      val index = beat * lanes + lane
      val valid = index < expected.length
      port.bits.laneValid(lane).expect(valid.B, s"$clue laneValid($lane), beat $beat")

      if (valid) {
        val actual = port.bits.data(lane).peek().litValue
        val difference = (actual - expected(index)).abs
        if (difference > tolerance) {
          fail(s"$clue output[$index]: actual=$actual, expected=${expected(index)}, difference=$difference")
        }
      }
    }

    port.bits.last.expect((beat == beats - 1).B, s"$clue last, beat $beat")
  }

  def sendTensor(clock: Clock, port: DecoupledIO[TensorTransfer], values: Seq[BigInt]): Unit = {
    val beats = tensorTransferCount(values.length, port.bits.data.length)
    port.valid.poke(false.B)

    for (beat <- 0 until beats) {
      while (!port.ready.peek().litToBoolean) {
        clock.step()
      }

      pokeTensorTransfer(port, values, beat)
      port.valid.poke(true.B)
      clock.step()
      port.valid.poke(false.B)
    }
  }

  def receiveTensor(clock: Clock, port: DecoupledIO[TensorTransfer], expected: Seq[BigInt], maxCycles: Long,
                    clue: String = "", stallFirstTransferCycles: Int = 0, tolerance: BigInt = 0): Long = {
    require(maxCycles > 0, s"Maximum cycle count must be positive, got $maxCycles")
    require(stallFirstTransferCycles >= 0, s"Stall cycle count must be non-negative, got $stallFirstTransferCycles")

    val beats = tensorTransferCount(expected.length, port.bits.data.length)
    var cycles = 0L
    port.ready.poke(false.B)

    for (beat <- 0 until beats) {
      while (!port.valid.peek().litToBoolean && cycles < maxCycles) {
        clock.step()
        cycles += 1
      }

      if (!port.valid.peek().litToBoolean) {
        fail(s"$clue output beat $beat did not become valid within $maxCycles cycles")
      }

      expectTensorTransfer(port, expected, beat, clue, tolerance)

      if (beat == 0 && stallFirstTransferCycles > 0) {
        clock.step(stallFirstTransferCycles)
        cycles += stallFirstTransferCycles
        port.valid.expect(true.B)
        expectTensorTransfer(port, expected, beat, clue, tolerance)
      }

      port.ready.poke(true.B)
      clock.step()
      cycles += 1
      port.ready.poke(false.B)
    }

    cycles
  }

  def transferTensor(clock: Clock, input: DecoupledIO[TensorTransfer], output: DecoupledIO[TensorTransfer],
                     values: Seq[BigInt], expected: Seq[BigInt], clue: String = "",
                     tolerance: BigInt = 0): Unit = {
    require(values.length == expected.length, s"Combinational transfer changes element count: ${values.length} != ${expected.length}")
    require(input.bits.data.length == output.bits.data.length, "Input and output TensorTransfer lane counts differ")

    val beats = tensorTransferCount(values.length, input.bits.data.length)
    input.valid.poke(false.B)
    output.ready.poke(false.B)

    for (beat <- 0 until beats) {
      pokeTensorTransfer(input, values, beat)
      input.valid.poke(true.B)

      input.ready.expect(false.B)
      output.valid.expect(true.B)
      expectTensorTransfer(output, expected, beat, clue, tolerance)

      clock.step()

      output.valid.expect(true.B)
      expectTensorTransfer(output, expected, beat, clue, tolerance)

      output.ready.poke(true.B)
      input.ready.expect(true.B)
      clock.step()

      input.valid.poke(false.B)
      output.ready.poke(false.B)
    }
  }

  def findNodeOfType[T](model: QuantizedModel, description: String)(select: PartialFunction[ModelNode, T]): T =
    model.nodes.collectFirst(select).getOrElse(
      throw new IllegalArgumentException(s"$description not found in model '${model.name}'")
    )

  def findNode(model: QuantizedModel, name: String): ModelNode =
    model.nodes.find(_.name == name).getOrElse(
      throw new IllegalArgumentException(s"Node '$name' not found in model '${model.name}'")
    )

  def findRequantizeAfter(model: QuantizedModel, startTensor: String): RequantizeNode = {
    def findNext(tensor: String, visited: Set[String]): RequantizeNode = {
      require(!visited.contains(tensor), s"Cycle detected while searching for requantization after '$startTensor'")

      val consumers = model.nodes.filter(_.inputTensor == tensor)
      require(consumers.length == 1, s"Expected exactly one consumer of '$tensor', found ${consumers.length}")

      consumers.head match {
        case node: RequantizeNode => node
        case node => findNext(node.outputTensor, visited + tensor)
      }
    }

    findNext(startTensor, Set.empty)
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

  def nodeInputInfo (model: QuantizedModel, node: ModelNode): TensorInfo =
    tensorInfo(model, node.inputTensor)

  def nodeOutputInfo(model: QuantizedModel, node: ModelNode): TensorInfo = {
    val input = nodeInputInfo(model, node)

    node match {
      case node: ConvNode => TensorInfo(node.outputShape, node.accumulator.bits, node.accumulator.signed)
      case _: ReLuNode => input
      case node: RequantizeNode => TensorInfo(input.shape, node.output.bits, node.output.signed)
      case node: FlattenNode => TensorInfo(node.outputShape, input.bits, input.signed)
      case node: LinearNode => TensorInfo(node.outputShape, node.accumulator.bits, node.accumulator.signed)
      case node: ReshapeNode => TensorInfo(node.outputShape, input.bits, input.signed)
      case node: SoftMaxNode => TensorInfo(node.outputShape, node.output.bits, node.output.signed)
      case node: TanhNode => TensorInfo(node.outputShape, node.output.bits, node.output.signed)
      case other => throw new IllegalArgumentException(s"Unsupported node type '${other.nodeType}'")
    }
  }

  def nodeVectorDirectory(modelName: String, node: ModelNode): Path = {
    val directoryName = node.name.replaceAll("[^A-Za-z0-9._-]+", "_").stripPrefix("_").stripSuffix("_")
    Paths.get("verification", "vectors", modelName, "nodes", directoryName)
  }

  def expectedCycles(model: QuantizedModel, node: ModelNode, parallelism: Int): Long = {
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
        outputBatches * (2L * macCycles + 2L)
      case linear: LinearNode =>
        require(parallelism > 0, s"MAC count must be positive, got $parallelism")
        val inFeatures = linear.weight.shape(1).toLong
        val outFeatures = linear.weight.shape(0).toLong
        val outputBatches = (outFeatures + parallelism - 1L) / parallelism
        outputBatches * (2L * inFeatures + 2L)
      case _: SoftMaxNode =>
        val elements = inputInfo.shape.product.toLong
        val batches = (elements + parallelism - 1L) / parallelism
        7L * batches
        // Remaining operators are combinational
      case _ => 0L
    }
  }

  def timeoutCycles(model: QuantizedModel, node: ModelNode, parallelism: Int): Long = {
    val expected = expectedCycles(model, node, parallelism)
    if (expected == 0) {
      1L
    } else {
      // 50% safety margin, with at least 100 extra cycles
      expected + math.max(expected / 2L, 100L)
    }
  }

  def expectedModelCycles(model: QuantizedModel, parallelism: Int): Long =
    model.nodes.map(node => expectedCycles(model, node, parallelism)).sum

  def timeoutModelCycles(model: QuantizedModel, parallelism: Int): Long = {
    val expected = expectedModelCycles(model, parallelism)
    expected + math.max(expected / 2L, 100L)
  }

  def wrapSigned(value: BigInt, bits: Int): BigInt = {
    val modulus = BigInt(1) << bits
    val wrapped = ((value % modulus) + modulus) % modulus

    if (wrapped.testBit(bits - 1))
      wrapped - modulus
    else
      wrapped
  }
}