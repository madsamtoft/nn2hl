import chisel3._
import chiseltest._
import model.ConvLayerInfo
import org.scalatest.flatspec.AnyFlatSpec

class TopConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  private def values(xs: Int*): Vector[BigInt] = xs.toVector.map(BigInt(_))
  private val pipeline = Vector(
    ConvLayerInfo(
      name = "edges", inChannels = 1, outChannels = 2, pixelX = 4, pixelY = 3,
      kernelSize = 2, weights = values(1, 0, -1, 2, -1, 1, 1, 0),
      bias = values(1, -2), requantizationScale = 0.5),
    ConvLayerInfo(
      name = "mix", inChannels = 2, outChannels = 3, pixelX = 3, pixelY = 2,
      kernelSize = 3, padding = 1,
      weights = Vector.tabulate(3 * 2 * 3 * 3)(i => BigInt((i * 7 + i / 9) % 5 - 2)),
      bias = values(-3, 1, 4), requantizationScale = 0.25, relu = true),
    ConvLayerInfo(
      name = "downsample", inChannels = 3, outChannels = 2, pixelX = 3, pixelY = 2,
      kernelSize = 1, stride = 2, weights = values(2, -1, 1, -2, 1, 1),
      bias = values(-2, 3), requantizationScale = 0.5)
  )
  private val tiny = Vector(ConvLayerInfo(
    name = "three_by_three", inChannels = 1, outChannels = 1,
    pixelX = 3, pixelY = 3, kernelSize = 3,
    weights = values(1, 0, 1, 0, 1, 0, 1, 0, 1), bias = values(2)))
  private val rounding = Vector(ConvLayerInfo(
    name = "round_and_saturate", inChannels = 1, outChannels = 4,
    pixelX = 1, pixelY = 1, kernelSize = 1,
    weights = values(127, -128, 1, -1), bias = values(0, 0, 1, -1),
    requantizationScale = 0.5))

  private def wrap32(value: BigInt): BigInt = {
    val modulus = BigInt(1) << 32
    ((value + (modulus >> 1)) % modulus + modulus) % modulus - (modulus >> 1)
  }

  private def reference(layer: ConvLayerInfo, input: Vector[BigInt]): Vector[BigInt] = {
    val multiplier = BigInt(Math.round(layer.requantizationScale * (1L << 30)))
    (for (o <- 0 until layer.outChannels;
          y <- 0 until layer.outputHeight;
          x <- 0 until layer.outputWidth) yield {
      val products = for (c <- 0 until layer.inChannels;
                          ky <- 0 until layer.kernelSize;
                          kx <- 0 until layer.kernelSize) yield {
        val iy = y * layer.stride + ky - layer.padding
        val ix = x * layer.stride + kx - layer.padding
        if (iy >= 0 && iy < layer.pixelY && ix >= 0 && ix < layer.pixelX) {
          val inputAddress = (c * layer.pixelY + iy) * layer.pixelX + ix
          val weightAddress = ((o * layer.inChannels + c) * layer.kernelSize + ky) * layer.kernelSize + kx
          input(inputAddress) * layer.weights(weightAddress)
        } else BigInt(0)
      }
      val sum = wrap32(products.sum + layer.bias(o))
      val activated = if (layer.relu) sum.max(BigInt(0)) else sum
      val rounded = (activated * multiplier + (BigInt(1) << 29)) >> 30
      rounded.max(BigInt(-128)).min(BigInt(127))
    }).toVector
  }

  for ((name, layers) <- Seq(
    "single output" -> tiny,
    "first layer in bank zero" -> pipeline.take(1),
    "two layers ending in bank one" -> pipeline.take(2),
    "three layers reusing bank zero" -> pipeline,
    "signed rounding and saturation" -> rounding)) {
    it should ("connect the shared convolution engine and data banks for " + name) in {
      test(new TopConvMAC(layers)).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
        dut.clock.setTimeout(0)
        val first = layers.head
        val finalDepth = layers.last.outputElements
        val cycleLimit = layers.map(l =>
          l.outputElements * (l.inChannels * l.kernelSize * l.kernelSize * 6 + 4) + 10).sum
        dut.io.start.poke(false.B)
        dut.io.readEnable.poke(true.B)
        dut.io.readAddress.poke(0.U)
        for (c <- 0 until first.inChannels; y <- 0 until first.pixelY; x <- 0 until first.pixelX)
          dut.io.in(c)(y)(x).poke(0.S)
        dut.clock.step(2)
        dut.io.busy.expect(false.B)
        dut.io.done.expect(false.B)
        dut.io.outputReady.expect(false.B)
        dut.io.readValid.expect(false.B)

        // Test each prefix separately as well as the complete three-layer
        // program, so all intermediate layer results receive a numerical check.
        for (sign <- Seq(1, -1)) {
          val input = Vector.tabulate(first.inputElements)(i =>
            BigInt(sign * (if (layers == rounding) 2 else i + 1)))
          val perLayer = layers.scanLeft(input)((data, layer) => reference(layer, data)).tail
          val expected = perLayer.last
          if (layers == tiny && sign == 1) assert(expected == values(27))
          if (layers == rounding && sign == 1) assert(expected == values(127, -128, 2, -1))
          for (c <- 0 until first.inChannels; y <- 0 until first.pixelY; x <- 0 until first.pixelX)
            dut.io.in(c)(y)(x).poke(input((c * first.pixelY + y) * first.pixelX + x).S)

          dut.io.start.poke(true.B)
          dut.io.readEnable.poke(true.B)
          dut.io.readAddress.poke(0.U)
          dut.clock.step()
          dut.io.start.poke(false.B)
          dut.io.busy.expect(true.B)
          dut.io.outputReady.expect(false.B)
          dut.io.readValid.expect(false.B) // A new start cancels host reads.
          dut.io.currentLayer.expect(0.U)
          dut.io.writeBank.expect(false.B)

          var cycle = 0
          var completedLayers = 0
          while (!dut.io.done.peek().litToBoolean && cycle < cycleLimit) {
            dut.io.busy.expect(true.B)
            dut.io.outputReady.expect(false.B)
            dut.io.readValid.expect(false.B) // Internal reads never leak to the host.
            val current = dut.io.currentLayer.peek().litValue.toInt
            assert(current >= 0 && current < layers.size)
            dut.io.writeBank.expect((current % 2 == 1).B)
            if (dut.io.layerDone.peek().litToBoolean) {
              assert(current == completedLayers, "Each layer must finish once in order")
              completedLayers += 1
            }
            dut.io.start.poke((cycle == 2).B) // Busy start is ignored.
            dut.clock.step()
            cycle += 1
          }
          assert(cycle < cycleLimit, s"TopConvMAC timed out after $cycleLimit cycles")
          assert(completedLayers == layers.size)
          dut.io.start.poke(false.B)
          dut.io.busy.expect(false.B)
          dut.io.done.expect(true.B)
          dut.io.outputReady.expect(true.B)
          dut.io.layerDone.expect(false.B)
          dut.io.finalBank.expect(((layers.size - 1) % 2 == 1).B)
          dut.io.readValid.expect(false.B)

          // Back-to-back synchronous reads in both directions verify that the
          // selected final bank retains every activation in CHW order.
          for (address <- (0 until finalDepth) ++ (0 until finalDepth).reverse) {
            dut.io.readEnable.poke(true.B)
            dut.io.readAddress.poke(address.U)
            dut.clock.step()
            dut.io.readValid.expect(true.B)
            dut.io.readData.expect(expected(address).S)
            dut.io.done.expect(false.B)
          }
          if ((BigInt(1) << dut.io.readAddress.getWidth) > finalDepth) {
            dut.io.readAddress.poke(finalDepth.U)
            dut.clock.step()
            dut.io.readValid.expect(false.B)
          }
          dut.io.readEnable.poke(false.B)
          dut.clock.step(2)
          dut.io.readValid.expect(false.B)
          dut.io.outputReady.expect(true.B)
        }

        // Aborting a transaction must revoke validity, even though RAM retains
        // old physical words. No stale completed result is exposed after reset.
        dut.io.start.poke(true.B)
        dut.clock.step()
        dut.io.start.poke(false.B)
        dut.clock.step(4)
        dut.reset.poke(true.B)
        dut.clock.step()
        dut.reset.poke(false.B)
        dut.io.readEnable.poke(true.B)
        dut.io.readAddress.poke(0.U)
        dut.clock.step(2)
        dut.io.busy.expect(false.B)
        dut.io.done.expect(false.B)
        dut.io.layerDone.expect(false.B)
        dut.io.outputReady.expect(false.B)
        dut.io.readValid.expect(false.B)
      }
    }
  }
}

