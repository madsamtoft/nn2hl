package generator

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class MemoryHandlerSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "one shared memory handler"

  it should "route all operations, swap only on final writes and reuse both memories" in {
    test(new MemoryHandler(32, 16, 4)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.io.loading.poke(true.B)
      dut.io.load.valid.poke(false.B)
      dut.io.load.bits.laneValid(0).poke(true.B)
      dut.io.load.bits.data(0).poke(0.S)
      dut.io.load.bits.last.poke(false.B)
      dut.io.write.valid.poke(false.B)
      dut.io.write.bits.laneValid(0).poke(true.B)
      dut.io.write.bits.data(0).poke(0.S)
      dut.io.write.bits.last.poke(false.B)
      dut.io.writeAddress.poke(0.U)
      dut.io.startOperation.poke(false.B)
      dut.io.startRead.poke(false.B)
      dut.io.resetTensor.poke(false.B)
      dut.io.outputLength.poke(1.U)
      dut.io.addressedOutput.poke(false.B)
      dut.io.read.ready.poke(false.B)
      dut.io.descriptor.address(0).poke(0.U)
      dut.io.descriptor.enable(0).poke(true.B)
      dut.io.descriptor.laneValid(0).poke(true.B)
      dut.io.descriptor.first.poke(false.B)
      dut.io.descriptor.endGroup.poke(false.B)
      dut.io.descriptor.last.poke(false.B)
      dut.io.descriptor.paddingValue.poke(0.S)
      dut.clock.step()

      def begin(length: Int, spaced: Boolean): Unit = {
        dut.io.outputLength.poke(length.U)
        dut.io.addressedOutput.poke(spaced.B)
        dut.io.startOperation.poke(true.B)
        dut.io.startRead.poke(true.B)
        dut.clock.step()
        dut.io.startOperation.poke(false.B)
        dut.io.startRead.poke(false.B)
      }
      def read(values: Seq[Int], start: Boolean = false, addresses: Seq[Int] = Seq.empty): Unit = {
        if (start) {
          dut.io.startRead.poke(true.B)
          dut.clock.step()
          dut.io.startRead.poke(false.B)
        }
        dut.io.read.ready.poke(true.B)
        var requested = 0
        var received = 0
        var cycles = 0
        var responseCycles = Vector.empty[Int]
        while (received < values.size && cycles < 100) {
          val index = requested min (values.size - 1)
          dut.io.descriptor.address(0).poke((if (addresses.isEmpty) index else addresses(index)).U)
          dut.io.descriptor.first.poke((index == 0).B)
          dut.io.descriptor.endGroup.poke((index == values.size - 1).B)
          dut.io.descriptor.last.poke((index == values.size - 1).B)
          if (dut.io.readAdvance.peek().litToBoolean) requested += 1
          if (dut.io.read.valid.peek().litToBoolean) {
            dut.io.read.bits.data(0).expect(values(received).S)
            dut.io.read.bits.first.expect((received == 0).B)
            dut.io.read.bits.last.expect((received == values.size - 1).B)
            responseCycles :+= cycles
            received += 1
          }
          dut.clock.step()
          cycles += 1
        }
        assert(requested == values.size && received == values.size)
        assert(responseCycles.sliding(2).forall(pair => pair(1) == pair(0) + 1))
        dut.io.readBusy.expect(false.B)
      }
      def write(values: Seq[Int], addresses: Seq[Int], sourceBefore: Boolean): Unit = {
        for ((value, index) <- values.zipWithIndex) {
          dut.io.sourceIsB.expect(sourceBefore.B)
          dut.io.write.valid.poke(true.B)
          dut.io.write.bits.data(0).poke(value.S)
          dut.io.write.bits.last.poke((index == values.size - 1).B)
          dut.io.writeAddress.poke(addresses(index).U)
          dut.io.write.ready.expect(true.B)
          dut.io.completed.expect((index == values.size - 1).B)
          dut.clock.step()
        }
        dut.io.write.valid.poke(false.B)
        dut.io.sourceIsB.expect((!sourceBefore).B)
        dut.io.sourceFull.expect(true.B)
      }
      for (run <- 0 until 2) {
        dut.io.loading.poke(true.B)
        for (i <- 0 until 4) {
          dut.io.load.valid.poke(true.B)
          dut.io.load.bits.data(0).poke((i + run).S)
          dut.io.load.bits.last.poke((i == 3).B)
          dut.io.load.ready.expect(true.B)
          dut.clock.step()
        }
        dut.io.load.valid.poke(false.B)
        dut.io.loading.poke(false.B)
        begin(3, spaced = false)
        read((0 until 4).map(_ + run))
        write(Seq(7, 8, 9), Seq(0, 1, 2), sourceBefore = false)
        begin(2, spaced = true)
        read(Seq(7, 8, 9))
        write(Seq(100, 200), Seq(0, 16), sourceBefore = true)
        read(Seq(100, 200), start = true, addresses = Seq(0, 16))
        dut.io.resetTensor.poke(true.B)
        dut.clock.step()
        dut.io.resetTensor.poke(false.B)
        dut.io.sourceIsB.expect(false.B)
        dut.io.loadingBusy.expect(false.B)
      }
    }
  }
}
