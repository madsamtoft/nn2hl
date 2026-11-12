package generator

import model._
import control.{AccessPattern, Sequential, Window, PoolWindow, StorageLayout}

/** Input access and stream-composition contract, used only during elaboration. */
sealed trait OperatorCapability
object OperatorCapability {
  case object MemoryBacked extends OperatorCapability
  // One row-major output per input, preserving laneValid/last and tensor shape.
  case object Elementwise extends OperatorCapability
  // A logical view; materialize only when storage/consumer compatibility requires it.
  case object LayoutBoundary extends OperatorCapability
}

/** Pure model-to-layout translation; no Chisel modules are constructed here. */
object NodeSemantics {
  def capability(node: ModelNode): OperatorCapability = node match {
    // Softmax rereads the source for maximum, normalization and probability passes.
    case _: ConvNode | _: LinearNode | _: MaxPoolNode | _: SoftmaxNode | _: AddNode => OperatorCapability.MemoryBacked
    case _: ReLUNode | _: RequantizeNode | _: TanhNode => OperatorCapability.Elementwise
    case _: FlattenNode | _: ReshapeNode => OperatorCapability.LayoutBoundary
    case other => throw new IllegalArgumentException(s"Unsupported node type: ${other.nodeType}")
  }

  def requiresMemory(node: ModelNode): Boolean = capability(node) == OperatorCapability.MemoryBacked

  /** Prove that the next stored consumer can retain the original physical blocks.
    * Flat readers can skip gaps incrementally. Window/grouped readers retain the
    * narrower one-block-per-channel contract; incompatible views compact first.
    */
  def acceptsStorage(node: ModelNode, input: TensorLayout, storage: StorageLayout): Boolean = storage match {
    case StorageLayout.Packed => true
    case StorageLayout.ChannelSpaced(elements, _) =>
      accessPattern(node, input) match {
        case p: Sequential if p.axis.isEmpty => true
        case _ => input.shape.length > 1 && input.shape.tail.product == elements
      }
  }

  def outputLayout(node: ModelNode, input: TensorLayout): TensorLayout = {
    def check(spec: QuantizedTensorSpec): Unit = require(spec.signed && spec.bits == input.bitWidth, s"${node.name}: incompatible signed input format")
    node match {
      case n: ConvNode => check(n.input); require(n.accumulator.signed); TensorLayout(n.outputShape, n.accumulator.bits)
      case n: LinearNode => check(n.input); require(n.accumulator.signed); TensorLayout(n.outputShape, n.accumulator.bits)
      case n: MaxPoolNode => check(n.input); require(n.output.signed && n.output.bits == input.bitWidth); TensorLayout(n.outputShape, n.output.bits)
      case n: SoftmaxNode => check(n.input); require(n.output.signed && n.outputShape == input.shape); TensorLayout(n.outputShape, n.output.bits)
      case n: TanhNode => check(n.input); require(n.output.signed && n.outputShape == input.shape); TensorLayout(n.outputShape, n.output.bits)
      case n: AddNode => check(n.input1); require(n.output.signed && n.outputShape == input.shape); TensorLayout(n.outputShape, n.output.bits)
      case n: RequantizeNode => require(n.output.signed); TensorLayout(input.shape, n.output.bits)
      case n: FlattenNode => val result = TensorLayout(n.outputShape, input.bitWidth); require(result.elements == input.elements); result
      case n: ReshapeNode => val result = TensorLayout(n.outputShape, input.bitWidth); require(result.elements == input.elements); result
      case _: ReLUNode => input
      case other => throw new IllegalArgumentException(s"Unsupported node type: ${other.nodeType}")
    }
  }

  /** Model semantics are translated once; the layer knows only access patterns. */
  def accessPattern(node: ModelNode, input: TensorLayout): AccessPattern =
    node match {
      case n: ConvNode =>
        val a = n.attributes

        require(input.shape.length == 3, "Expected input shape (C, H, W)")
        require(
          a.kernelShape.length == 2 &&
            a.kernelShape(0) == a.kernelShape(1),
          "Only square kernels are supported"
        )
        require(
          a.strides.length == 2 && a.strides(0) == a.strides(1),
          "Only equal horizontal and vertical strides are supported"
        )
        require(
          a.pads.length == 4 && a.pads.forall(_ == a.pads.head),
          "Only symmetric padding is supported"
        )
        require(a.dilations == Seq(1, 1), "Dilation is not supported")
        require(a.group == 1, "Grouped convolution is not supported")

        Window(
          inChannels = input.shape(0),
          outChannels = n.weight.shape.head,
          height = input.shape(1),
          width = input.shape(2),
          kernelSize = a.kernelShape.head,
          stride = a.strides.head,
          padding = a.pads.head,
          parallelism = 1 // Placeholder
        )

      case n: LinearNode =>
        Sequential(
          input.shape,
          broadcastOutputs = Some(n.weight.shape.head)
        )

      case n: MaxPoolNode =>
        val p = PoolWindow(input.shape, n.attributes.kernelShape,
          n.attributes.strides, n.attributes.pads, input.bitWidth)
        require(Seq(p.channels, p.outputHeight, p.outputWidth) == n.outputShape,
          s"${n.name}: pooling output shape mismatch")
        p

      case n: SoftmaxNode =>
        Sequential(
          input.shape,
          axis = Some(n.attributes.axis),
          passes = 3,
          finalFlatPass = true
        )

      case _ =>
        Sequential(input.shape)
    }

}
