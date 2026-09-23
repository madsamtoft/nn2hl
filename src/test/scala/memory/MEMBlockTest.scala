import memory.MEMBlock
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import chisel3.experimental.BundleLiterals._

class MEMBlockTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "memory.MEMBlock"

  it should "write and read from MEMBlock" in {
    test(new MEMBlock(32, 8)).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
            // Write value 42 to address 3


        dut.io.writeAddress.poke(3.U) 
        dut.io.writeData.poke(42.S) 
        dut.io.writeEnable.poke(true.B) 
        dut.clock.step(1)

        
        dut.io.writeEnable.poke(false.B)
        dut.io.readEnable.poke(true.B)
        dut.io.readAddress.poke(3.U)

        dut.clock.step(1)

        dut.io.readValid.expect(true.B)
        dut.io.readData.expect(42.S)
    }
  }
}
