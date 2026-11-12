package generator

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class MemoryHandlerSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "one shared memory handler"

  it should "route all operations, swap only on final writes and reuse both memories" in {
    test(new MemoryHandler(32, 16, 4)).withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
      dut.io.saveToSkip.poke(false.B)
      dut.io.skipOnly.poke(false.B)
      dut.io.readSkip.poke(false.B)
      dut.io.skipReadAddress.valid.poke(false.B)
      dut.io.skipReadAddress.bits.poke(0.U)
      dut.io.load.active.poke(true.B)
      dut.io.load.stream.valid.poke(false.B)
      dut.io.load.stream.bits.laneValid(0).poke(true.B)
      dut.io.load.stream.bits.data(0).poke(0.S)
      dut.io.load.stream.bits.last.poke(false.B)
      dut.io.write.stream.valid.poke(false.B)
      dut.io.write.stream.bits.laneValid(0).poke(true.B)
      dut.io.write.stream.bits.data(0).poke(0.S)
      dut.io.write.stream.bits.last.poke(false.B)
      dut.io.write.address.poke(0.U)
      dut.io.writeConfig.start.poke(false.B)
      dut.io.read.start.poke(false.B)
      dut.io.resetTensor.poke(false.B)
      dut.io.writeConfig.length.poke(1.U)
      dut.io.writeConfig.addressed.poke(false.B)
      dut.io.read.out.ready.poke(false.B)
      dut.io.read.request.address(0).poke(0.U)
      dut.io.read.request.enable(0).poke(true.B)
      dut.io.read.request.laneValid(0).poke(true.B)
      dut.io.read.request.first.poke(false.B)
      dut.io.read.request.endGroup.poke(false.B)
      dut.io.read.request.last.poke(false.B)
      dut.io.read.request.paddingValue.poke(0.S)
      dut.clock.step()

      def begin(length: Int, spaced: Boolean): Unit = {
        dut.io.writeConfig.length.poke(length.U)
        dut.io.writeConfig.addressed.poke(spaced.B)
        dut.io.writeConfig.start.poke(true.B)
        dut.io.read.start.poke(true.B)
        dut.clock.step()
        dut.io.writeConfig.start.poke(false.B)
        dut.io.read.start.poke(false.B)
      }
      def read(values: Seq[Int], start: Boolean = false, addresses: Seq[Int] = Seq.empty): Unit = {
        if (start) {
          dut.io.read.start.poke(true.B)
          dut.clock.step()
          dut.io.read.start.poke(false.B)
        }
        dut.io.read.out.ready.poke(true.B)
        var requested = 0
        var received = 0
        var cycles = 0
        var responseCycles = Vector.empty[Int]
        while (received < values.size && cycles < 100) {
          val index = requested min (values.size - 1)
          dut.io.read.request.address(0).poke((if (addresses.isEmpty) index else addresses(index)).U)
          dut.io.read.request.first.poke((index == 0).B)
          dut.io.read.request.endGroup.poke((index == values.size - 1).B)
          dut.io.read.request.last.poke((index == values.size - 1).B)
          if (dut.io.read.advance.peek().litToBoolean) requested += 1
          if (dut.io.read.out.valid.peek().litToBoolean) {
            dut.io.read.out.bits.data(0).expect(values(received).S)
            dut.io.read.out.bits.first.expect((received == 0).B)
            dut.io.read.out.bits.last.expect((received == values.size - 1).B)
            responseCycles :+= cycles
            received += 1
          }
          dut.clock.step()
          cycles += 1
        }
        assert(requested == values.size && received == values.size)
        assert(responseCycles.sliding(2).forall(pair => pair(1) == pair(0) + 1))
        dut.io.read.busy.expect(false.B)
      }
      def write(values: Seq[Int], addresses: Seq[Int], sourceBefore: Boolean): Unit = {
        for ((value, index) <- values.zipWithIndex) {
          dut.io.status.sourceIsB.expect(sourceBefore.B)
          dut.io.write.stream.valid.poke(true.B)
          dut.io.write.stream.bits.data(0).poke(value.S)
          dut.io.write.stream.bits.last.poke((index == values.size - 1).B)
          dut.io.write.address.poke(addresses(index).U)
          dut.io.write.stream.ready.expect(true.B)
          dut.io.write.completed.expect((index == values.size - 1).B)
          dut.clock.step()
        }
        dut.io.write.stream.valid.poke(false.B)
        dut.io.status.sourceIsB.expect((!sourceBefore).B)
        dut.io.status.sourceFull.expect(true.B)
      }
      for (run <- 0 until 2) {
        dut.io.load.active.poke(true.B)
        for (i <- 0 until 4) {
          dut.io.load.stream.valid.poke(true.B)
          dut.io.load.stream.bits.data(0).poke((i + run).S)
          dut.io.load.stream.bits.last.poke((i == 3).B)
          dut.io.load.stream.ready.expect(true.B)
          dut.clock.step()
        }
        dut.io.load.stream.valid.poke(false.B)
        dut.io.load.active.poke(false.B)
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
        dut.io.status.sourceIsB.expect(false.B)
        dut.io.load.busy.expect(false.B)
      }
    }
  }
}
