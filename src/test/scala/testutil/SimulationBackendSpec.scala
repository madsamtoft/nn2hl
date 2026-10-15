package testutil

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorFlags
import firrtl.options.TargetDirAnnotation
import java.nio.file.{Files, Paths}
import org.scalatest.flatspec.AnyFlatSpec

class BackendProbe extends Module {
  val io = IO(new Bundle {
    val in = Input(UInt(8.W))
    val out = Output(UInt(8.W))
  })
  io.out := RegNext(io.in, 0.U)
}

class SimulationBackendSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "simulator selection and Verilator aggregate builds"

  it should "honor the selected backend without requiring a caller backend annotation" in {
    val annotations = SimulationBackend.select(Seq.empty)
    assert(annotations.contains(VerilatorBackendAnnotation) ==
      sys.props.get("simulator").contains("verilator"))
  }

  it should "simulate registered behavior and override incompatible split-build requests" in {
    val directory = Paths.get("build", "simulator-regression")
    test(new BackendProbe).withAnnotations(SimulationBackend.select(Seq(
      TargetDirAnnotation(directory.toString),
      VerilatorFlags(Seq("--output-split", "1", "--output-split-cfuncs", "1", "--output-split-ctrace", "1"))
    ))) { dut =>
      dut.io.in.poke(37.U)
      dut.clock.step()
      dut.io.out.expect(37.U)
      dut.io.in.poke(92.U)
      dut.io.out.expect(37.U)
      dut.clock.step()
      dut.io.out.expect(92.U)
    }
    if (sys.props.get("simulator").contains("verilator")) {
      val makefile = directory.resolve("verilated/VBackendProbe_classes.mk")
      assert(Files.exists(makefile), "Selected Verilator must actually generate a native build")
      assert(Files.readString(makefile).contains("VM_PARALLEL_BUILDS = 0"))
    }
  }
}
