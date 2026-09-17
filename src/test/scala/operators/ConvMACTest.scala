package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  it should "load and hold configuration until another load or reset" in {
    test(new ConvMAC).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      dut.io.start.poke(false.B)
      dut.io.activationValid.poke(false.B)
      dut.io.activation.poke(0.S)
      dut.io.weight.poke(0.S)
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
  it should "wait for operands and clear an in-flight operation on reset" in {
    test(new ConvMAC) { dut =>
      dut.io.info.elements.values.foreach {
        case x: UInt => x.poke(1.U)
        case x: SInt => x.poke(3.S)
      }
      dut.io.info.padding.poke(0.U)
      dut.io.start.poke(false.B)
      dut.io.load.poke(true.B)
      dut.io.activationValid.poke(false.B)
      dut.io.activation.poke((-4).S)
      dut.io.weight.poke(5.S)
      dut.clock.step()
      dut.io.load.poke(false.B)
      dut.io.start.poke(true.B)
      dut.clock.step()
      dut.io.start.poke(false.B)
      dut.io.weightReadEnable.expect(false.B)
      dut.io.weightAddress.expect(0.U)
      dut.clock.step()
      for (_ <- 0 until 3) {
        dut.io.weightReadEnable.expect(false.B)
        dut.io.resultValid.expect(false.B)
        dut.io.busy.expect(true.B)
        dut.clock.step()
      }
      dut.io.activationValid.poke(true.B)
      dut.clock.step()
      dut.io.activationValid.poke(false.B)
      dut.io.weightReadEnable.expect(true.B)
      dut.clock.step(2)
      dut.io.resultValid.expect(true.B)
      dut.io.result.expect((-17).S)
      dut.clock.step()
      dut.io.finish.expect(true.B)
      dut.io.busy.expect(false.B)
      dut.io.start.poke(true.B)
      dut.clock.step(2)
      dut.io.start.poke(false.B)
      dut.reset.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)
      dut.io.busy.expect(false.B)
      dut.io.loaded.expect(false.B)
      dut.io.finish.expect(false.B)
      dut.io.resultValid.expect(false.B)
      dut.io.start.poke(true.B)
      dut.clock.step()
      dut.io.busy.expect(false.B)
    }
  }
}
