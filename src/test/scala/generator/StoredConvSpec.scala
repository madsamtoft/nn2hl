package generator

import chisel3._
import chiseltest._
import java.nio.file.Paths
import model._
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils.{sendTensor, receiveTensor}

class StoredConvSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "stored convolution results"

  it should "finish the convolution memory before running requantization" in {
    val model = ModelLoader.loadFrom(Paths.get("src/test/resources/models/tiny_conv_int8/model.json"))
    val conv = model.nodes.collectFirst { case n: ConvNode => n }.get
    val requant = model.nodes.collectFirst { case n: RequantizeNode => n }.get
    val weights = model.parameter(conv.weight.name).values
    val bias = model.parameter(conv.bias.name).values.head
    val multiplier = BigInt(math.round(requant.requantization.scale * (1L << 32)))
    val unit = BigInt(1) << 32
    def quantize(value: BigInt): BigInt = {
      val product = value * multiplier
      val whole = product >> 32
      val remainder = product - whole * unit
      val rounded = whole + (if (remainder > unit / 2 ||
        (remainder == unit / 2 && whole.testBit(0))) 1 else 0)
      (rounded + requant.output.zeroPoint).max(-128).min(127)
    }
    val plan = SchedulingPlan.build(model, chainOperators = false)
    assert(plan.stages.size == 2 && plan.stages.head.output.bitWidth == 32)
    test(new ModelExecutor(model, 1, chainOperators = false)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      for (run <- 0 until 2) {
        val input = (0 until 16).map(i => BigInt(i - 8 + run))
        val expected = for (y <- 0 until 3; x <- 0 until 3) yield {
          val taps = for (ky <- 0 until 2; kx <- 0 until 2)
            yield input((y + ky) * 4 + x + kx) * weights(ky * 2 + kx)
          quantize(bias + taps.sum)
        }
        sendTensor(dut.clock, dut.io.in, input)
        receiveTensor(dut.clock, dut.io.out, expected, 3000L, "Stored convolution and requantization")
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
      }
    }
  }
}
