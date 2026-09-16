package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  it should "load and hold configuration until another load or reset" in {
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      dut.io.info.elements.values.foreach { case x: UInt => x.poke(3.U); case x: SInt => x.poke((-3).S) }
      dut.io.load.poke(false.B)
      dut.clock.step()
      dut.io.loaded.expect(false.B)
      dut.io.activeInfo.pixelX.expect(0.U)
      dut.io.load.poke(true.B)
      dut.clock.step()
      dut.io.loaded.expect(true.B)
      dut.io.activeInfo.elements.values.foreach { case x: UInt => x.expect(3.U); case x: SInt => x.expect((-3).S) }
      dut.io.load.poke(false.B)
      dut.io.info.pixelX.poke(7.U)
      dut.clock.step(2)
      dut.io.activeInfo.pixelX.expect(3.U)
      dut.reset.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)
      dut.io.loaded.expect(false.B)
      dut.io.activeInfo.elements.values.foreach { case x: UInt => x.expect(0.U); case x: SInt => x.expect(0.S) }
    }
  }
}
