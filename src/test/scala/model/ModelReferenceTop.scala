package model

import chisel3._
import chisel3.util.MixedVec
import testHelper.TestUtils._
import topHelper.TensorUtils.tensor

class ModelReferenceTop(modelName: String) extends Module {

  private val model = ModelLoader.load(modelName)
  private val inputName = model.inputs.head.name
  private val outputName = model.outputs.head.tensor.getOrElse(model.outputs.head.name)

  private val inputInfo = tensorInfo(model, inputName)
  private val outputInfo = tensorInfo(model, outputName)

  private val nodeInfos = model.nodes.map { node =>nodeOutputInfo(model, node) }

  val io = IO(new Bundle {
    val in = Input(tensor(inputInfo.shape, SInt(inputInfo.bits.W)))
    val out = Output(tensor(outputInfo.shape, SInt(outputInfo.bits.W)))
    val nodes = Output(MixedVec(nodeInfos.map { info => Vec(info.shape.product, SInt(info.bits.W)) }))
  })

  private def getElements(data: Data): Seq[SInt] =
    data match {
      case value: SInt => Seq(value)
      case vec: Vec[_] => vec.getElements.flatMap(getElements)
      case other => throw new IllegalArgumentException(s"Unsupported data type: $other")
    }

  val input = HardwareTensor(io.in, inputInfo.shape, inputInfo.bits)
  val graph = ModelGraph.build(model, input)
  io.out := graph.output.data

  graph.nodeOutputs.zipWithIndex.foreach {
    case (output, index) =>
      val elements = getElements(output.data)
      require(elements.length == nodeInfos(index).shape.product,
        s"Node '${model.nodes(index).name}' " + s"produced ${elements.length} elements, " + s"expected ${nodeInfos(index).shape.product}")

      io.nodes(index) := VecInit(elements)
  }
}