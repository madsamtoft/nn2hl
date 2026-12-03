package testutil

import chisel3._
import chiseltest._
import interfaces.TensorStreamIO
import org.scalatest.exceptions.TestFailedException
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils._

/** Test-only peer for exercising watchdog failures, without a model or memory fabric. */
class TransferProgressProbe(readyAfter: Int, outputs: Int = 0) extends Module {
  val io = IO(new TensorStreamIO(1, 8, 8))
  private val elapsed = RegInit(0.U(8.W))
  when(elapsed =/= 255.U) { elapsed := elapsed + 1.U }
  io.in.ready := elapsed >= readyAfter.U
  private val emitted = RegInit(0.U(8.W))
  io.out.valid := emitted < outputs.U
  io.out.bits.data(0) := (emitted + 42.U).asSInt
  io.out.bits.laneValid(0) := true.B
  io.out.bits.last := emitted === (outputs max 1).U - 1.U
  when(io.out.fire) { emitted := emitted + 1.U }
}

class TensorTransferSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "bounded tensor transfer helpers"
  private val clue = "model=watchdog_probe P=1 schedule=seed-24302"

  it should "bound blocked input loading and report transaction state" in {
    test(new TransferProgressProbe(100)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.out.ready.poke(false.B)
      val error = intercept[TestFailedException] {
        sendTensor(dut.clock, dut.io.in, Seq(BigInt(7)), 3, clue)
      }
      for (detail <- Seq(clue, "phase=load", "cycles=3 limit=3", "accepted_input_packets=0/1",
        "accepted_output_packets=0", "valid=true ready=false", "last=true", "laneValid=[true]", "data=[7]")) {
        assert(error.getMessage.contains(detail), error.getMessage)
      }
    }
  }

  it should "preserve handshake cycle counts when input readiness is delayed" in {
    test(new TransferProgressProbe(3)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.out.ready.poke(false.B)
      assert(sendTensor(dut.clock, dut.io.in, Seq(BigInt(7), BigInt(8)), 5, clue) == 5L)
      dut.io.in.valid.expect(false.B)
    }
  }

  it should "bound missing outputs and report accepted counts" in {
    test(new TransferProgressProbe(0)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.in.valid.poke(false.B)
      val error = intercept[TestFailedException] {
        receiveTensor(dut.clock, dut.io.out, Seq(BigInt(42)), 3, s"$clue accepted_input_packets=1/1")
      }
      for (detail <- Seq(clue, "phase=drain", "cycles=3 limit=3", "accepted_input_packets=1/1",
        "accepted_output_packets=0/1", "valid=false ready=false")) {
        assert(error.getMessage.contains(detail), error.getMessage)
      }
    }
  }

  it should "include accepted transfers in both phase budgets even without stalls" in {
    test(new TransferProgressProbe(0, outputs = 2)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.out.ready.poke(false.B)
      val loadError = intercept[TestFailedException] {
        sendTensor(dut.clock, dut.io.in, Seq(BigInt(7), BigInt(8)), 1, clue)
      }
      assert(loadError.getMessage.contains("accepted_input_packets=1/2"))
      dut.io.in.valid.poke(false.B)
      val drainError = intercept[TestFailedException] {
        receiveTensor(dut.clock, dut.io.out, Seq(BigInt(42), BigInt(43)), 1, clue)
      }
      assert(drainError.getMessage.contains("accepted_output_packets=1/2"))
      assert(drainError.getMessage.contains("cycles=1 limit=1"))
    }
  }
}
