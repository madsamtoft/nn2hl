import chisel3._
import chiseltest._
import memory.MemHandler
import org.scalatest.flatspec.AnyFlatSpec

class MemHandlerTest extends AnyFlatSpec with ChiselScalatestTester {
  it should "read each address once in order, stop, and restart on either bank" in {
    test(new MemHandler(8)) { dut =>
      dut.io.start.poke(false.B)
      dut.io.sourceBank.poke(false.B)
      dut.io.inputCount.poke(8.U)
      dut.io.writeEnable.poke(false.B)
      dut.io.writeData.poke(0.S)
      for (port <- Seq(dut.io.memBlock0IO, dut.io.memBlock1IO)) {
        port.readValid.poke(false.B)
        port.readData.poke(0.S)
      }
      for ((bank, count) <- Seq((false, 8), (true, 1), (false, 3))) {
        val source = if (bank) dut.io.memBlock1IO else dut.io.memBlock0IO
        val other = if (bank) dut.io.memBlock0IO else dut.io.memBlock1IO
        dut.io.sourceBank.poke(bank.B)
        dut.io.inputCount.poke(count.U)
        dut.io.start.poke(true.B)
        dut.clock.step()
        dut.io.start.poke(false.B)
        dut.io.inputCount.poke(1.U) // The count was captured on start.
        for (address <- 0 until count) {
          source.readEnable.expect(true.B)
          source.readAddress.expect(address.U)
          other.readEnable.expect(false.B)
          dut.clock.step()
          source.readValid.poke(true.B)
          source.readData.poke((address + 10).S)
          dut.io.dataValid.expect(true.B)
          dut.io.dataOut.expect((address + 10).S)
        }
        source.readEnable.expect(false.B)
        dut.clock.step()
        source.readValid.poke(false.B)
        dut.io.dataValid.expect(false.B)
        // Each run restarts the destination counter, including after a full bank.
        for (address <- 0 until count) {
          dut.io.writeEnable.poke(false.B)
          dut.io.writeAddress.expect(address.U)
          dut.clock.step(2)
          dut.io.writeAddress.expect(address.U)
          other.writeEnable.expect(false.B)
          dut.io.writeEnable.poke(true.B)
          dut.io.writeData.poke((address - 4).S)
          source.writeEnable.expect(false.B)
          other.writeEnable.expect(true.B)
          other.writeAddress.expect(address.U)
          other.writeData.expect((address - 4).S)
          dut.clock.step()
          dut.io.writeEnable.poke(false.B)
          dut.io.writeAddress.expect((address + 1).U)
        }
        dut.clock.step(2)
        source.readEnable.expect(false.B)
      }
    }
  }
}
