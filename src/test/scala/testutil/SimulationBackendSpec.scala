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

  it should "retire finished CI fixtures and retain failed simulator diagnostics" in {
    val keys = Seq("nn2hl.ciResults", "nn2hl.ciPython")
    val saved = keys.map(key => key -> sys.props.get(key))
    val results = Files.createTempDirectory("nn2hl-fixture-results-")
    val prefix = "ci-retirement-" + java.util.UUID.randomUUID().toString
    try {
      sys.props("nn2hl.ciResults") = results.toString
      sys.props("nn2hl.ciPython") = saved.toMap.apply("nn2hl.ciPython").getOrElse("python3")
      for (fail <- Seq(false, true)) {
        val name = s"$prefix-$fail"
        val directory = Paths.get("test_run_dir", chiseltest.experimental.sanitizeFileName(name))
        val outcome = CiSimulationArtifacts.withFixture(name) {
          org.scalatest.OutcomeOf.outcomeOf {
            test(new BackendProbe).withAnnotations(SimulationBackend.select(Seq(
              TargetDirAnnotation(directory.toString), WriteVcdAnnotation))) { dut =>
              dut.io.in.poke(37.U); dut.clock.step(); dut.io.out.expect(37.U)
              assert(Files.exists(directory))
              if (fail) throw new IllegalStateException("intentional fixture failure")
            }
            // Cleanup must also wait for assertions AFTER test(...) returns.
            assert(Files.exists(directory))
          }
        }
        assert(outcome.isFailed == fail)
        assert(Files.exists(directory) == fail)
        if (fail) {
          assert(outcome.toOption.get.getMessage == "intentional fixture failure")
          val files = Files.walk(directory)
          try {
            import scala.jdk.CollectionConverters._
            val paths = files.iterator().asScala.toVector
            assert(paths.exists(_.toString.endsWith(".vcd")))
            assert(paths.exists(_.toString.endsWith(".fir")))
            if (sys.props.get("simulator").contains("verilator"))
              assert(paths.exists(_.toString.endsWith(".sv")))
            assert(!paths.exists(p => Seq(".gch", ".pch", ".o", ".a").exists(p.toString.endsWith)))
          } finally files.close()
        }
      }
      val exception = new java.io.IOException("intentional elaboration failure")
      val name = s"$prefix-exception"
      val directory = Paths.get("test_run_dir", chiseltest.experimental.sanitizeFileName(name))
      val caught = intercept[java.io.IOException] {
        CiSimulationArtifacts.withFixture(name) {
          Files.createDirectories(directory)
          Files.writeString(directory.resolve("partial.fir"), "diagnostic")
          Files.writeString(directory.resolve("partial.gch"), "bulk")
          throw exception
        }
      }
      assert(caught eq exception)
      assert(Files.exists(directory.resolve("partial.fir")))
      assert(!Files.exists(directory.resolve("partial.gch")))
      var entered = false
      intercept[IllegalArgumentException] {
        CiSimulationArtifacts.withFixture(name) { entered = true; org.scalatest.Succeeded }
      }
      assert(!entered, "Existing evidence must be rejected before starting another simulator")
      sys.props.remove("nn2hl.ciResults")
      assert(CiSimulationArtifacts.withFixture(name) { org.scalatest.Succeeded }.isSucceeded)
      assert(Files.exists(directory.resolve("partial.fir")), "Local runs must retain outputs")
    } finally {
      saved.foreach { case (key, value) =>
        value match {
          case Some(original) => sys.props(key) = original
          case None => sys.props.remove(key)
        }
      }
    }
  }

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
