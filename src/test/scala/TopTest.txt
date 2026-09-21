import chisel3._
import chiseltest._
import model.ConvLayerInfo
import org.scalatest.flatspec.AnyFlatSpec

class TopTest extends AnyFlatSpec with ChiselScalatestTester {
  private def reference(l: ConvLayerInfo, input: Seq[Int], weights: Seq[Int]): Seq[Int] = {
    for (oc <- 0 until l.outChannels; y <- 0 until l.outputHeight; x <- 0 until l.outputWidth) yield {
      var sum = l.bias
      for (ic <- 0 until l.inChannels; ky <- 0 until l.kernelSize; kx <- 0 until l.kernelSize) {
        val iy = y * l.stride + ky - l.padding
        val ix = x * l.stride + kx - l.padding
        if (iy >= 0 && iy < l.pixelY && ix >= 0 && ix < l.pixelX) {
          sum += input((ic * l.pixelY + iy) * l.pixelX + ix) *
            weights(((oc * l.inChannels + ic) * l.kernelSize + ky) * l.kernelSize + kx)
        }
      }
      val multiplier = BigInt(Math.round(l.requantizationScale * (1L << 30)))
      val rounded = (BigInt(sum) * multiplier + (BigInt(1) << 29)) >> 30
      val clipped = rounded.max(BigInt(-128)).min(BigInt(127)).toInt
      if (l.relu) math.max(0, clipped) else clipped
    }
  }

  private val programs = Seq(
    Seq(ConvLayerInfo("padded", 2, 2, 3, 3, 3, stride = 2, padding = 1, bias = -3, requantizationScale = 0.5),
      ConvLayerInfo("next", 2, 1, 2, 2, 2, bias = -7, relu = true)),
    Seq(ConvLayerInfo("pointwise", 1, 2, 3, 1, 1, bias = 2, requantizationScale = 0.5)),
    Seq(ConvLayerInfo("overflow", 1, 1, 1, 1, 1, bias = Int.MaxValue))
  )
  for ((layers, program) <- programs.zipWithIndex) {
    it should s"compute and write back program $program with signed arithmetic and bank reuse" in {
      test(new Top(layers.map(_.copy(bias = 0)))) { dut =>
        dut.io.memoryAccess.poke(true.B)
        dut.io.sourceBank.poke(true.B)
        dut.io.weight.poke(0.S)
        dut.io.bias.poke(0.S)
        dut.io.start.poke(false.B)
        dut.io.load.poke(false.B)
        dut.io.layerIndex.poke(0.U)
        for (port <- Seq(dut.io.memBlock0IO, dut.io.memBlock1IO)) {
          port.writeEnable.poke(false.B)
          port.writeAddress.poke(0.U)
          port.writeData.poke(0.S)
          port.readEnable.poke(false.B)
          port.readAddress.poke(0.U)
        }
        var input: Seq[Int] = (0 until layers.head.inputElements).map(i => if (program == 2) 127 else (i * 31 % 255) - 127)
        for ((value, address) <- input.zipWithIndex) {
          dut.io.memBlock1IO.writeEnable.poke(true.B)
          dut.io.memBlock1IO.writeAddress.poke(address.U)
          dut.io.memBlock1IO.writeData.poke(value.S)
          dut.clock.step()
        }
        dut.io.memBlock1IO.writeEnable.poke(false.B)
        var sourceBank = true
        // Run the last layer twice to check restart and configuration retention.
        for (index <- layers.indices ++ Seq(layers.size - 1)) {
          val layer = layers(index)
          val weights = (0 until layer.outChannels * layer.inChannels * layer.kernelSize * layer.kernelSize)
            .map(i => if (program == 2) 127 else (i * 7 % 17) - 8)
          val expected = reference(layer, input, weights)
          dut.io.memoryAccess.poke(true.B)
          dut.io.bias.poke(layer.bias.S)
          dut.io.layerIndex.poke(index.U)
          dut.io.load.poke(true.B)
          dut.clock.step()
          dut.io.load.poke(false.B)
          dut.io.bias.poke(0.S)
          dut.io.memoryAccess.poke(false.B)
          dut.io.sourceBank.poke(sourceBank.B)
          dut.io.start.poke(true.B)
          dut.clock.step()
          dut.io.weight.poke(0.S)
          dut.io.bias.poke(0.S)
          dut.io.start.poke(false.B)
          dut.io.busy.expect(true.B)
          // Attempts to reload, change banks, or access memory cannot interrupt a run.
          dut.io.sourceBank.poke((!sourceBank).B)
          dut.io.load.poke(true.B)
          dut.io.layerIndex.poke(0.U)
          dut.io.memoryAccess.poke(true.B)
          var cycles = 0
          var seen = 0
          while (!dut.io.finish.peek().litToBoolean && cycles < 10000) {
            val weightAddress = dut.io.weightAddress.peek().litValue.toInt
            dut.io.weight.poke(weights(weightAddress).S)
            if (dut.io.dataValid.peek().litToBoolean) {
              assert(seen < expected.size)
              dut.io.resultAddress.expect(seen.U)
              dut.io.dataOut.expect(expected(seen).S)
              seen += 1
            }
            dut.clock.step()
            cycles += 1
          }
          assert(cycles < 10000, "Convolution timed out")
          assert(seen == expected.size)
          dut.io.busy.expect(false.B)
          dut.io.activeInfo.pixelX.expect(layer.pixelX.U)
          dut.io.load.poke(false.B)
          dut.io.bias.poke(0.S)
          val destination = if (sourceBank) dut.io.memBlock0IO else dut.io.memBlock1IO
          for ((value, address) <- expected.zipWithIndex) {
            destination.readEnable.poke(true.B)
            destination.readAddress.poke(address.U)
            dut.clock.step()
            destination.readValid.expect(true.B)
            destination.readData.expect(value.S)
            dut.io.finish.expect(false.B)
          }
          destination.readEnable.poke(false.B)
          // Switch banks only between distinct layers. Repeat reads the same original input.
          if (index < layers.size - 1) {
            input = expected
            sourceBank = !sourceBank
          }
        }
      }
    }
  }
}
