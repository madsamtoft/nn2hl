package memory

import chisel3._
import chisel3.util._
import interfaces.TensorMemoryIO
import config.Verification

/** One tensor store, striped across parallelism banks (no replicated tensor copies).
  * One distinct address per bank can be read each cycle; equal addresses broadcast.
  * Conflicts are collected while request is held. The complete response still
  * appears exactly one cycle after request && ready, preserving operator timing.
  * readAfterFull is an elaboration-time policy for whole-tensor execution. It
  * removes per-lane write-frontier comparisons; standalone streaming users keep
  * progressive reads with the default policy.
  */
class TensorMemory(capacity: Int, parallelism: Int, dataWidth: Int, readAfterFull: Boolean = false) extends Module {
  require(capacity > 0 && capacity < Int.MaxValue && parallelism > 0 && dataWidth > 0)
  private val depth = ((capacity.toLong + parallelism - 1) / parallelism).toInt
  private val rowWidth = math.max(1, log2Ceil(depth))
  private val countWidth = math.max(1, log2Ceil(capacity + 1))
  val io = IO(new TensorMemoryIO(parallelism, capacity, dataWidth))

  // Each scalar is stored exactly once: bank = address % P, row = address / P.
  val banks = Seq.fill(parallelism) { SyncReadMem(depth, SInt(dataWidth.W)) } //TODO: Proper Memory Implementation
  private val writeRow = RegInit(0.U(rowWidth.W))
  private val written = RegInit(0.U(countWidth.W))
  private val complete = RegInit(false.B)
  private val released = RegInit(false.B)
  io.write.ready := !complete && !io.clear
  io.written := written
  io.full := complete
  val nextWritten = written +& PopCount(io.write.bits.laneValid)

  for ((bank, lane) <- banks.zipWithIndex) {
    when(io.write.fire && io.write.bits.laneValid(lane)) {
      bank.write(writeRow, io.write.bits.data(lane))
    }
  }

  private val served = RegInit(0.U(parallelism.W))
  private val available = if (readAfterFull) complete else (0 until parallelism).map(lane => !io.read.enable(lane) || io.read.address(lane) < written).reduce(_ && _)
  private val canIssue = io.read.request && available && !released && !io.clear
  private val issuedByBank = Wire(Vec(parallelism, UInt(parallelism.W)))
  private val returnedByBank = RegNext(issuedByBank, VecInit(Seq.fill(parallelism)(0.U(parallelism.W))))
  private val bankData = Wire(Vec(parallelism, SInt(dataWidth.W)))

  for ((bank, index) <- banks.zipWithIndex) {
    val candidates = VecInit((0 until parallelism).map { lane =>
      canIssue && io.read.enable(lane) && !served(lane) && io.read.address(lane) % parallelism.U === index.U
    })
    val chosen = PriorityEncoder(candidates.asUInt)
    val chosenRow = io.read.address(chosen) / parallelism.U
    bankData(index) := bank.read(chosenRow, candidates.asUInt.orR)
    issuedByBank(index) := VecInit((0 until parallelism).map { lane =>
      candidates(lane) && io.read.address(lane) / parallelism.U === chosenRow
    }).asUInt
  }

  private val issued = issuedByBank.reduce(_ | _)
  private val remaining = io.read.enable.asUInt & ~(served | issued)
  io.read.ready := available && !released && !io.clear && !remaining.orR
  io.read.dataValid := RegNext(io.read.fire, false.B) && !io.clear
  private val responseEnable = RegEnable(io.read.enable, io.read.fire)
  private val collected = Reg(Vec(parallelism, SInt(dataWidth.W)))

  for (lane <- 0 until parallelism) {
    val returned = VecInit(returnedByBank.map(mask => mask(lane)))
    val value = Mux1H((0 until parallelism).map(bank => returned(bank) -> bankData(bank)))
    when(returned.asUInt.orR) { collected(lane) := value }
    io.read.data(lane) := Mux(io.read.dataValid && responseEnable(lane), Mux(returned.asUInt.orR, value, collected(lane)), 0.S)
  }

  when(canIssue) { served := served | issued }
  when(io.read.fire) { served := 0.U }

  // Requests may span several bank cycles, so the reader must retain the request.
  Verification {
    val savedAddresses = RegEnable(io.read.address, canIssue && !served.orR)
    val savedEnables = RegEnable(io.read.enable, canIssue && !served.orR)
    when(served.orR && !io.clear) {
      assert(io.read.request, "TensorMemory request withdrawn during bank service")
      assert(io.read.address.asUInt === savedAddresses.asUInt && io.read.enable.asUInt === savedEnables.asUInt, "TensorMemory request changed during bank service")
    }
  }

  io.length.foreach { length =>
    assert(length > 0.U && length <= capacity.U, "Tensor length exceeds memory capacity")
    when(io.write.fire) {
      when(io.write.bits.last) {
        assert(nextWritten === length, "Final tensor beat does not match the configured length")
      }.otherwise {
        assert(nextWritten < length, "Non-final tensor beat reaches the configured length")
      }
    }
    when(io.read.request) {
      for (lane <- 0 until parallelism) {
        when(io.read.enable(lane)) {
          assert(io.read.address(lane) < length, "Read address outside the current tensor")
        }
      }
    }
  }
  when(io.write.fire) {
    assert(io.write.bits.laneValid.asUInt.orR, "Tensor beat must contain valid elements")
    for (lane <- 1 until parallelism) { assert(!io.write.bits.laneValid(lane) || io.write.bits.laneValid(lane - 1), "Valid lanes must form a prefix") }
    assert(nextWritten <= capacity.U, "Tensor writes exceed memory capacity")
    when(!io.write.bits.last) {
      assert(io.write.bits.laneValid.asUInt.andR, "Only the final tensor beat may be partial")
    }
    written := nextWritten
    when(io.write.bits.last) { complete := true.B }.otherwise { writeRow := writeRow + 1.U }
  }
  when(io.read.request) {
    for (lane <- 0 until parallelism) {
      when(io.read.enable(lane)) { assert(io.read.address(lane) < capacity.U, "Read address outside memory capacity") }
    }
  }
  when(io.read.release) { released := true.B }
  private val recycle = (complete || (io.write.fire && io.write.bits.last)) && (released || io.read.release)
  when(io.clear || recycle) {
    writeRow := 0.U
    written := 0.U
    complete := false.B
    released := false.B
    served := 0.U
  }
}
