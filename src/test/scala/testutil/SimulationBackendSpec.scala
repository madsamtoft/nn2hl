package testutil

import chisel3._
import chiseltest._
import chiseltest.simulator.{VerilatorCFlags, VerilatorFlags}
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
  behavior of "simulator selection and Verilator separate compilation"

  it should "honor the selected backend without requiring a caller backend annotation" in {
    val annotations = SimulationBackend.select(Seq.empty)
    assert(annotations.contains(VerilatorBackendAnnotation) ==
      sys.props.get("simulator").contains("verilator"))
  }

  it should "simulate registered behavior with independent C++ units and bounded build jobs" in {
    val directory = Paths.get("build", "simulator-regression")
    Files.createDirectories(directory)
    val observedThreads = directory.resolve("context-threads.txt").toAbsolutePath
    Files.deleteIfExists(observedThreads)
    val contextProbe = directory.resolve("context-probe.h").toAbsolutePath
    // Observe the native context during library initialization, before the model
    // is constructed. Java's ThreadMXBean cannot count Verilator's worker threads.
    Files.writeString(contextProbe, s"""
      |#include "verilated.h"
      |#include <cstdio>
      |namespace {
      |const bool record_context_threads = [] {
      |  auto* file = std::fopen(R"($observedThreads)", "a");
      |  if (file) {
      |    std::fprintf(file, "%u\\n", Verilated::defaultContextp()->threads());
      |    std::fclose(file);
      |  }
      |  return true;
      |}();
      |}
      |""".stripMargin)
    test(new BackendProbe).withAnnotations(SimulationBackend.select(Seq(
      TargetDirAnnotation(directory.toString),
      VerilatorCFlags(Seq("-include", s"\"$contextProbe\"")),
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
      val nativeDirectory = directory.resolve("verilated")
      assert(Files.exists(nativeDirectory.resolve("VBackendProbe")),
        "Selected Verilator must actually build and execute a native simulator")
      assert(!Files.exists(nativeDirectory.resolve("VBackendProbe__ALL.cpp")),
        "Generated sources must compile separately, even below the split threshold")
      assert(Files.exists(nativeDirectory.resolve("VBackendProbe.o")))
      assert(Files.exists(nativeDirectory.resolve("VBackendProbe___024root__Slow.o")))
      val generatedCommand = Files.readString(nativeDirectory.resolve("VBackendProbe__verFiles.dat"))
      val split = sys.props.get("verilatorOutputSplit").map(_.toInt).getOrElse(5000)
      for (flag <- Seq("--output-split", "--output-split-cfuncs")) {
        val values = (flag + " ([0-9]+)").r.findAllMatchIn(generatedCommand).map(_.group(1).toInt).toSeq
        assert(values.nonEmpty && values.last == split,
          s"Configured $flag=$split must reach Verilator after caller-supplied flags: $values")
      }
      val jobs = sys.props.get("verilatorJobs").map(_.toInt).getOrElse(1)
      assert(Runtime.getRuntime.availableProcessors() == jobs,
        "ChiselTest's make -j must use the configured compiler job count")
      val counts = Files.readString(observedThreads).trim.split("\\s+").map(_.toInt)
      assert(counts.nonEmpty && counts.forall(_ == 1),
        s"Single-threaded models must not allocate host-sized context pools: ${counts.toSeq}")
    }
  }
}
