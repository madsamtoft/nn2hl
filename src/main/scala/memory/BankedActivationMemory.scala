package memory

import chisel3._
import chisel3.util._
import config.Profiling
import interfaces.StreamChecks

/** Shared ping-pong fabric for P>1 execution; P=1 retains MemoryHandler.
  * Composes four parts:
  *  - ActivationBufferOwnership: configure, A/B source/destination roles, completion.
  *  - BankedReadEngine: one slot per accepted read through response consumption;
  *    ports choose the oldest requesting slot independently, delivery is FIFO.
  *  - BankedWriteEngine: queued write packets retired on physical commit.
  *  - BankedActivationStorage: P scalar or P/2 dual-port banks per buffer; lane
  *    b and lane b+P/2 use separate ports of dual-port bank b.
  */
class BankedActivationMemory(capacity: Int, parallelism: Int, dataWidth: Int,
                             queueDepth: Int = 0, tagWidth: Int = 8,
                             dualPortActivation: Boolean = false,
                             pipelining: Boolean = config.MemoryPipelining.enabled,
                             singleBuffer: Boolean = false) extends Module {
  require(parallelism > 0 && isPow2(parallelism))
  require(dataWidth > 0 && tagWidth > 0)
  require(!dualPortActivation || parallelism >= 2, "Dual-port activation layout requires P>=2")
  val bankCount = if (dualPortActivation) parallelism / 2 else parallelism
  val banking = ActivationBanking(capacity, bankCount)
  val slots: Int = if (queueDepth == 0) math.max(4, 2 * parallelism) else queueDepth
  val pipelinePlan = config.MemoryPipelining.plan(pipelining, parallelism, bankCount, slots, capacity, dataWidth)
  println(s"Activation memory: P=$parallelism banks=$bankCount slots=$slots pipelining=$pipelining $pipelinePlan")
  require(slots > 0 && isPow2(slots), "Transaction slots must be a positive power of two")
  private val slotCountWidth = math.max(1, log2Ceil(slots + 1))
  val io = IO(new BankedActivationIO(capacity, parallelism, dataWidth, tagWidth))
  val traffic = if (Profiling.enabled) Some(IO(Output(new Bundle {
    val reads = UInt(log2Ceil(parallelism + 1).W)
    val writes = UInt(log2Ceil(parallelism + 1).W)
  }))) else None
  // Restart cancels transactions and ownership metadata, never clears the RAMs.
  val storage = withReset(reset.asBool || io.restart) {
    Module(new BankedActivationStorage(banking, parallelism, dataWidth, dualPortActivation, singleBuffer))
  }
  withReset(reset.asBool || io.restart) {
    val running = !reset.asBool && !io.restart
    val ownership = Module(new ActivationBufferOwnership(capacity, singleBuffer))
    val reads = Module(new BankedReadEngine(banking, parallelism, dataWidth, slots, tagWidth,
      dualPortActivation, pipelinePlan, singleBuffer))
    val writes = Module(new BankedWriteEngine(banking, parallelism, dataWidth, slots,
      dualPortActivation, pipelinePlan))

    val active = ownership.io.active
    val loading = ownership.io.loading
    val readCount = reads.io.count
    val writeCount = writes.io.count

    // Ownership: configure, buffer roles and stage completion.
    ownership.io.running := running
    ownership.io.configure <> io.configure
    ownership.io.readIdle := readCount === 0.U
    ownership.io.writeIdle := writeCount === 0.U
    ownership.io.writesDone := writes.io.writesDone
    ownership.io.finalQueued := writes.io.finalQueued
    io.sourceIsB := ownership.io.sourceIsB
    io.sourceFull := ownership.io.sourceFull
    io.writeActive := active
    io.completed := ownership.io.completed

    // Read engine: request slots, issue and ordered responses.
    reads.io.read <> io.read
    io.response <> reads.io.response
    reads.io.running := running
    reads.io.acceptEnabled := ownership.io.readAcceptEnabled
    reads.io.sourceIsB := ownership.io.sourceIsB
    reads.io.dataFromA := storage.io.dataFromA
    reads.io.dataFromB := storage.io.dataFromB
    reads.io.validFromA := storage.io.validFromA
    reads.io.validFromB := storage.io.validFromB
    io.readBusy := readCount =/= 0.U

    // Write engine: packet queue, physical commit and fill accounting.
    writes.io.write <> io.write
    writes.io.running := running
    writes.io.active := active
    writes.io.begin := io.configure.fire
    writes.io.length := io.configure.bits.length
    writes.io.finish := ownership.io.fillComplete
    io.enqueued := writes.io.enqueued
    io.committed := writes.io.committed

    // Storage: per-port commands routed to the source/destination buffer.
    storage.io.sourceIsB := ownership.io.sourceIsB
    storage.io.writeToB := ownership.io.writeToB
    storage.io.readEnable := reads.io.readEnable
    storage.io.readAddress := reads.io.address
    storage.io.writeEnable := writes.io.writeEnable
    storage.io.writeAddress := writes.io.address
    storage.io.writeData := writes.io.data

    traffic.foreach { t =>
      t.reads := PopCount(reads.io.readEnable)
      t.writes := PopCount(writes.io.writeEnable)
    }

    // Diagnostic-only occupancy and fill/drain measurements. Reservations
    // include all pipeline state, so these counts span acceptance to commit
    // (writes) or external consumption (reads), not just physical RAM issue.
    Profiling {
      val peakReads = RegInit(0.U(slotCountWidth.W))
      val peakWrites = RegInit(0.U(slotCountWidth.W))
      val readsIssued = RegInit(0.U(64.W))
      val writesIssued = RegInit(0.U(64.W))
      val drainCycles = RegInit(0.U(64.W))
      when(io.configure.fire) {
        peakReads := 0.U; peakWrites := 0.U
        readsIssued := 0.U; writesIssued := 0.U; drainCycles := 0.U
      }.elsewhen(active) {
        when(readCount > peakReads) { peakReads := readCount }
        when(writeCount > peakWrites) { peakWrites := writeCount }
        readsIssued := readsIssued + PopCount(reads.io.readEnable)
        writesIssued := writesIssued + PopCount(writes.io.writeEnable)
        when(writes.io.finalQueued) { drainCycles := drainCycles + 1.U }
      }
      when(io.completed) {
        printf(p"MEMORY-MEASURE P=${parallelism.U} load=$loading peak_read_slots=$peakReads peak_write_slots=$peakWrites physical_reads=$readsIssued physical_writes=$writesIssued final_enqueue_to_complete=$drainCycles\n")
      }
    }
    StreamChecks.assertStable(io.response, io.restart)
  }
}
