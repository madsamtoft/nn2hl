package model

import chisel3._
import chisel3.util.MixedVec
import testHelper.TestUtils._
import topHelper.TensorUtils.tensor

class ModelReferenceTop(model: QuantizedModel, nodes: Seq[ModelNode], inputInfo: TensorInfo, outputInfos: Seq[TensorInfo]) extends Module {
  require(nodes.nonEmpty,
    "ModelReferenceTop requires at least one node"
  )

  require(nodes.length == outputInfos.length,
    s"Expected one output info per node, got " + s"${nodes.length} nodes and ${outputInfos.length} output infos"
  )

  private val finalOutputInfo = outputInfos.last

  val io = IO(new Bundle {
    val in = Input(tensor(inputInfo.shape, SInt(inputInfo.bits.W)))
    val out = Output(tensor(finalOutputInfo.shape, SInt(finalOutputInfo.bits.W)))
    val nodes = Output(MixedVec(outputInfos.map { info => Vec(info.shape.product, SInt(info.bits.W)) }))
  })

  private def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case other => throw new IllegalArgumentException(s"Unsupported data type: $other")
    }

  // Block input
  var current = HardwareTensor(io.in, inputInfo.shape, inputInfo.bits)

  // Build nodes sequentially
  val nodeOutputs = nodes.map { node =>
      val output = ModelBuilder.build(model, node, current)
      current = output
      output
    }

  // Expose intermediate node outputs
  nodeOutputs.zipWithIndex.foreach {
    case (output, index) =>
      val elements = getElements(output.data)
      val expectedInfo = outputInfos(index)

      require(output.shape == expectedInfo.shape,
        s"Node '${nodes(index).name}' produced shape " + s"${output.shape.mkString("[", ", ", "]")}, expected " + s"${expectedInfo.shape.mkString("[", ", ", "]")}"
      )

      require(output.bitWidth == expectedInfo.bits,
        s"Node '${nodes(index).name}' produced ${output.bitWidth} bits, " + s"expected ${expectedInfo.bits}"
      )

      require(elements.length == expectedInfo.shape.product,
        s"Node '${nodes(index).name}' produced ${elements.length} elements, " + s"expected ${expectedInfo.shape.product}"
      )
      io.nodes(index) := VecInit(elements)}

  // Block output
  io.out := nodeOutputs.last.data
}