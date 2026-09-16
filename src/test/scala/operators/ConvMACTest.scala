package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  private case class Shape(ic: Int, oc: Int, h: Int, w: Int, k: Int, s: Int = 1, p: Int = 0) {
    val oh: Int = (h + 2 * p - k) / s + 1
    val ow: Int = (w + 2 * p - k) / s + 1
  }

  private def wrap32(value: BigInt): BigInt = {
    val modulus = BigInt(1) << 32
    ((value + (modulus >> 1)) % modulus + modulus) % modulus - (modulus >> 1)
  }

  private def configure(dut: ConvMAC, shape: Shape): Unit = {
    dut.io.info.inChannels.poke(shape.ic.U)
    dut.io.info.outChannels.poke(shape.oc.U)
    dut.io.info.pixelX.poke(shape.w.U)
    dut.io.info.pixelY.poke(shape.h.U)
    dut.io.info.kernelSize.poke(shape.k.U)
    dut.io.info.stride.poke(shape.s.U)
    dut.io.info.padding.poke(shape.p.U)
    dut.io.info.outputHeight.poke(shape.oh.U)
    dut.io.info.outputWidth.poke(shape.ow.U)
  }

  private def initialize(dut: ConvMAC): Unit = {
    dut.clock.setTimeout(0)
    dut.io.start.poke(false.B)
    dut.io.in.poke(0.S)
    dut.io.inValid.poke(false.B)
    dut.io.weight.poke(0.S)
    dut.io.bias.poke(0.S)
    configure(dut, Shape(1, 1, 1, 1, 1))
    dut.clock.step(2)
    dut.io.busy.expect(false.B)
    dut.io.done.expect(false.B)
    dut.io.outValid.expect(false.B)
    dut.io.inReadEnable.expect(false.B)
  }

  private def exercise(dut: ConvMAC, shape: Shape, run: Int): Unit = {
    import shape._
    val input = Vector.tabulate(ic * h * w)(i =>
      if (run == 2) -128 else (i + 1) * (if (run == 0) 1 else -1))
    val weights = Vector.tabulate(oc * ic * k * k) { index =>
      val o = index / (ic * k * k)
      val c = (index / (k * k)) % ic
      val tap = index % (k * k)
      if (run == 2) -128 else if (tap % 2 == 0) o + c + 1 else -1
    }
    val biases = Vector.tabulate(oc)(o =>
      if (run == 2) BigInt(Int.MaxValue) else BigInt(o + 2))
    val expectedRequests = scala.collection.mutable.ArrayBuffer.empty[Int]
    val expected = (for (o <- 0 until oc; y <- 0 until oh; x <- 0 until ow) yield {
      val products = for (c <- 0 until ic; ky <- 0 until k; kx <- 0 until k) yield {
        val iy = y * s + ky - p
        val ix = x * s + kx - p
        if (iy >= 0 && iy < h && ix >= 0 && ix < w) {
          val address = (c * h + iy) * w + ix
          expectedRequests += address
          BigInt(input(address)) * weights(((o * ic + c) * k + ky) * k + kx)
        } else BigInt(0)
      }
      wrap32(products.sum + biases(o))
    }).toVector

    configure(dut, shape)
    dut.io.start.poke(true.B)
    dut.clock.step()
    dut.io.start.poke(false.B)
    dut.io.busy.expect(true.B)
    // Configuration is captured at start, so changes during a transaction must
    // not alter dimensions or flattening of addresses.
    configure(dut, Shape(1, 1, 1, 1, 1))

    var pending: Option[(Int, Int)] = None
    val actualRequests = scala.collection.mutable.ArrayBuffer.empty[Int]
    var received = 0
    var cycle = 0
    val limit = expected.size * (ic * k * k * 8 + 4) + 20
    while (!dut.io.done.peek().litToBoolean && cycle < limit) {
      dut.io.busy.expect(true.B)
      dut.io.start.poke((cycle == 1).B) // Must be ignored while computing.

      val weightAddress = dut.io.weightAddress.peek().litValue.toInt
      val biasAddress = dut.io.biasAddress.peek().litValue.toInt
      assert(weightAddress >= 0 && weightAddress < weights.size)
      assert(biasAddress >= 0 && biasAddress < biases.size)
      dut.io.weight.poke(weights(weightAddress).S)
      dut.io.bias.poke(biases(biasAddress).S)
      dut.io.inValid.poke(false.B)

      if (dut.io.inReadEnable.peek().litToBoolean) {
        assert(pending.isEmpty, "Only one image read may be outstanding")
        val address = dut.io.inAddress.peek().litValue.toInt
        assert(address >= 0 && address < input.size)
        actualRequests += address
        // Alternate one-, two-, and three-cycle memory response delays.
        pending = Some((address, 1 + (actualRequests.size % 3)))
      }
      pending match {
        case Some((address, 0)) =>
          dut.io.in.poke(input(address).S)
          dut.io.inValid.poke(true.B)
          pending = None
        case Some((address, delay)) =>
          pending = Some((address, delay - 1))
        case None =>
      }

      if (dut.io.outValid.peek().litToBoolean) {
        assert(received < expected.size, "Unexpected extra convolution output")
        dut.io.outAddress.expect(received.U)
        dut.io.out.expect(expected(received).S)
        received += 1
      }
      dut.clock.step()
      cycle += 1
    }
    assert(cycle < limit, s"Convolution timed out after $limit cycles")
    assert(received == expected.size)
    assert(actualRequests.toVector == expectedRequests.toVector,
      "Image requests must visit each valid tap in channel/row/column order")
    assert(pending.isEmpty)
    dut.io.start.poke(false.B)
    dut.io.inValid.poke(false.B)
    dut.io.done.expect(true.B)
    dut.io.busy.expect(false.B)
    dut.io.outValid.expect(false.B)
    dut.clock.step(2)
    dut.io.done.expect(false.B)
    dut.io.inReadEnable.expect(false.B)
    dut.io.outValid.expect(false.B)
  }

  for (shape <- Seq(
    Shape(1, 1, 3, 3, 3),
    Shape(1, 1, 3, 4, 2),
    Shape(2, 3, 4, 5, 3, 2, 1),
    Shape(1, 1, 1, 1, 1),
    Shape(2, 2, 1, 2, 3, 1, 2),
    Shape(3, 2, 2, 3, 1))) {
    it should ("stream outputs for " + shape.toString) in {
      test(new ConvMAC(shape.ic, shape.oc, shape.h, shape.w, shape.k, shape.s, shape.p))
        .withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
          initialize(dut)
          for (run <- 0 until 3) exercise(dut, shape, run)

          configure(dut, shape)
          dut.io.start.poke(true.B)
          dut.clock.step()
          dut.io.start.poke(false.B)
          dut.clock.step(3)
          dut.reset.poke(true.B)
          dut.clock.step()
          dut.reset.poke(false.B)
          dut.clock.step(2)
          dut.io.busy.expect(false.B)
          dut.io.done.expect(false.B)
          dut.io.outValid.expect(false.B)
          dut.io.inReadEnable.expect(false.B)
          exercise(dut, shape, 0)
        }
    }
  }

  it should "reuse the same MAC with different layer dimensions at runtime" in {
    test(new ConvMAC(3, 3, 4, 5, 3, 2, 2))
      .withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
        initialize(dut)
        for ((shape, run) <- Seq(
          Shape(1, 2, 3, 4, 2) -> 0,
          Shape(2, 3, 4, 5, 3, 2, 1) -> 1,
          Shape(3, 1, 1, 2, 1) -> 2,
          Shape(1, 1, 1, 1, 1) -> 0)) {
          exercise(dut, shape, run)
        }
      }
  }
}
