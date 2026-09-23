package model

object InspectNetworkPlan {

  def main(args: Array[String]): Unit = {

    require(
      args.length == 1,
      "Usage: runMain model.InspectNetworkPlan <model-name>"
    )

    val plan =
      NetworkCompiler.compile(args(0))

    println(s"Compiled model: ${plan.modelName}")
    println(s"Activation memory size: ${plan.activationMemorySize}")
    println(s"Total weights: ${plan.weights.length}")

    plan.convolutions.foreach { op =>

      println()
      println(s"Conv ${op.layerIndex}: ${op.info.name}")

      println(
        s"  Input:  " +
          s"${op.info.inChannels} x " +
          s"${op.info.pixelY} x " +
          s"${op.info.pixelX}"
      )

      println(
        s"  Output: " +
          s"${op.info.outChannels} x " +
          s"${op.info.outputHeight} x " +
          s"${op.info.outputWidth}"
      )

      println(s"  Kernel: ${op.info.kernelSize}")
      println(s"  Stride: ${op.info.stride}")
      println(s"  Padding: ${op.info.padding}")

      println(
        s"  Bank: ${op.sourceBank} -> ${op.destinationBank}"
      )

      println(s"  Weight base: ${op.weightBase}")
      println(s"  Weights: ${op.weights.mkString("[", ", ", "]")}")
      println(s"  Bias: ${op.bias}")

      println(
        s"  Requantization scale: " +
          s"${op.info.requantizationScale}"
      )

      println(s"  ReLU: ${op.info.relu}")
    }
  }
}