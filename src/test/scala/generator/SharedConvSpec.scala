package generator

import chisel3._
import chisel3.stage.ChiselStage
import chiseltest._
import java.nio.file.Paths
import model.ModelLoader
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils.{sendTensor, receiveTensor}

class SharedConvSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "document-configured shared convolution traversal"
  private def model = ModelLoader.loadFrom(Paths.get("src/test/resources/models/shared_conv_int8/model.json"))

  it should "elaborate exactly one physical WindowControl for two convolution layers" in {
    val circuit = (new ChiselStage).emitChirrtl(new ModelExecutor(model, 1),
      Array("--target-dir", "build/shared-controller-check"))
    val instances = circuit.linesIterator.map(_.trim.split("\\s+")).count { fields =>
      fields.length >= 4 && fields(0) == "inst" && fields(2) == "of" &&
        fields(3).matches("WindowControl(?:_[0-9]+)?")
    }
    assert(instances == 1, s"Expected one WindowControl instance, found $instances")
    def count(module: String): Int = circuit.linesIterator.map(_.trim.split("\\s+")).count { fields =>
      fields.length >= 4 && fields(0) == "inst" && fields(2) == "of" &&
        fields(3).matches(module + "(?:_[0-9]+)?")
    }
    assert(count("MemoryHandler") == 1, "All operations must share one memory handler")
    assert(count("TensorMemory") == 2, "Handler must own exactly two tensor memories")
  }

  it should "load two different layer configurations and finish each stored result before switching" in {
    test(new ModelExecutor(model, 1)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      for (run <- 0 until 2) {
        val input = (0 until 20).map(i => BigInt((i + run) % 4))
        val middle = for (oc <- 0 until 2; y <- 0 until 3; x <- 0 until 4) yield {
          val sum = (for (ky <- 0 until 2; kx <- 0 until 2)
            yield input((y + ky) * 5 + x + kx)).sum
          sum + (if (oc == 0) 1 else -1)
        }
        val expected = for (y <- 0 until 2; x <- 0 until 2) yield {
          (for (ic <- 0 until 2; ky <- 0 until 3; kx <- 0 until 3) yield {
            val iy = y * 2 + ky - 1
            val ix = x * 2 + kx - 1
            if (iy >= 0 && iy < 3 && ix >= 0 && ix < 4) middle(ic * 12 + iy * 4 + ix)
            else BigInt(0)
          }).sum.max(-128).min(127)
        }
        sendTensor(dut.clock, dut.io.in, input)
        receiveTensor(dut.clock, dut.io.out, expected, 10000L, "Shared convolution controller")
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
      }
    }
  }

  it should "store the 4x4 one-to-two-channel result with packed channels and drain both channels" in {
    val fixture = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))
    assert(SchedulingPlan.build(fixture).capacity == 18)
    test(new ModelExecutor(fixture, 1)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      for (run <- 0 until 2) {
        val input = (0 until 16).map(i => BigInt(i + run))
        val first = for (y <- 0 until 3; x <- 0 until 3) yield {
          (for (ky <- 0 until 2; kx <- 0 until 2) yield input((y + ky) * 4 + x + kx)).sum
        }
        sendTensor(dut.clock, dut.io.in, input)
        receiveTensor(dut.clock, dut.io.out, first ++ first.map(_ * 2), 10000L,
          "Window-controlled channel writes")
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
      }
    }
  }

}
