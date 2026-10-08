package memory

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class TensorMemoryTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "scalar sequential TensorMemory"

  private def initialize(dut: TensorMemory, length: Int): Unit = {
    dut.io.clear.poke(false.B)
    dut.io.length.foreach(_.poke(length.U))
    dut.io.write.valid.poke(false.B)
    dut.io.write.bits.data(0).poke(0.S)
    dut.io.write.bits.laneValid(0).poke(true.B)
    dut.io.write.bits.last.poke(false.B)
    dut.io.read.request.poke(false.B)
    dut.io.read.address(0).poke(0.U)
    dut.io.read.enable(0).poke(true.B)
    dut.io.read.release.poke(false.B)
    dut.io.writeLayout.foreach { address =>
      address.enabled.poke(true.B)
      address.address.poke(0.U)
    }
    dut.clock.step()
  }

  private def read(dut: TensorMemory, address: Int, value: Int, enabled: Boolean = true): Unit = {
    dut.io.read.request.poke(true.B)
    dut.io.read.address(0).poke(address.U)
    dut.io.read.enable(0).poke(enabled.B)
    dut.io.read.ready.expect(true.B)
    dut.clock.step()
    dut.io.read.request.poke(false.B)
    dut.io.read.dataValid.expect(true.B)
    dut.io.read.data(0).expect((if (enabled) value else 0).S)
    dut.clock.step()
    dut.io.read.dataValid.expect(false.B)
  }

  it should "fill before reading, return signed data in one cycle and reuse storage" in {
    test(new TensorMemory(10, 1, 8)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      initialize(dut, 10)
      for (run <- 0 until 2) {
        val values = (0 until 10).map(i => i - 5 + run)
        dut.io.read.request.poke(true.B)
        dut.io.read.address(0).poke(0.U)
        for ((value, index) <- values.zipWithIndex) {
          dut.io.read.ready.expect(false.B)
          dut.io.read.dataValid.expect(false.B)
          dut.io.write.valid.poke(true.B)
          dut.io.write.ready.expect(true.B)
          dut.io.write.bits.data(0).poke(value.S)
          dut.io.write.bits.last.poke((index == 9).B)
          dut.clock.step()
          dut.io.written.expect((index + 1).U)
          dut.io.full.expect((index == 9).B)
        }
        dut.io.write.valid.poke(false.B)
        dut.io.read.request.poke(false.B)
        dut.io.write.ready.expect(false.B)
        for (address <- Seq(9, 0, 5, 2, 8, 1, 3, 4, 6, 7)) read(dut, address, values(address))
        read(dut, 0, 0, enabled = false)
        dut.io.read.release.poke(true.B)
        dut.clock.step()
        dut.io.read.release.poke(false.B)
        dut.io.full.expect(false.B)
        dut.io.written.expect(0.U)
        dut.io.write.ready.expect(true.B)
        dut.io.read.ready.expect(false.B)
      }
    }
  }

  it should "store controller-supplied physical addresses and clear for a new tensor" in {
    test(new TensorMemory(32, 1, 32, addressedWrites = true))
      .withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
        initialize(dut, 18)
        val addresses = (0 until 9) ++ (16 until 25)
        val values = (0 until 18).map(i => 100 + i)
        for ((address, index) <- addresses.zipWithIndex) {
          // An idle cycle must not increment the stored-element count.
          dut.io.write.valid.poke(false.B)
          dut.clock.step()
          dut.io.written.expect(index.U)
          dut.io.writeLayout.get.address.poke(address.U)
          dut.io.write.valid.poke(true.B)
          dut.io.write.bits.data(0).poke(values(index).S)
          dut.io.write.bits.last.poke((index == 17).B)
          dut.io.write.ready.expect(true.B)
          dut.clock.step()
        }
        dut.io.write.valid.poke(false.B)
        dut.io.full.expect(true.B)
        for ((address, value) <- addresses.zip(values).reverse) read(dut, address, value)
        dut.io.clear.poke(true.B)
        dut.io.write.ready.expect(false.B)
        dut.io.read.ready.expect(false.B)
        dut.clock.step()
        dut.io.clear.poke(false.B)
        dut.io.full.expect(false.B)
        dut.io.written.expect(0.U)
        dut.io.write.ready.expect(true.B)
      }
  }

  it should "preserve an accepted response while clearing the completed tensor" in {
    test(new TensorMemory(8, 1, 8)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      initialize(dut, 2)
      for (i <- 0 until 2) {
        dut.io.write.valid.poke(true.B)
        dut.io.write.bits.data(0).poke((41 + i).S)
        dut.io.write.bits.last.poke((i == 1).B)
        dut.clock.step()
      }
      dut.io.write.valid.poke(false.B)
      dut.io.read.request.poke(true.B)
      dut.io.read.address(0).poke(1.U)
      dut.io.read.ready.expect(true.B)
      dut.clock.step()
      dut.io.read.request.poke(false.B)
      dut.io.clear.poke(true.B)
      dut.io.read.ready.expect(false.B)
      dut.io.read.dataValid.expect(true.B)
      dut.io.read.data(0).expect(42.S)
      dut.clock.step()
      dut.io.clear.poke(false.B)
      dut.io.read.dataValid.expect(false.B)
      dut.io.written.expect(0.U)
      dut.io.full.expect(false.B)
    }
  }

}
