package memory

import chisel3._
import chisel3.util._
import config.Profiling
import interfaces.StreamChecks

/** Shared ping-pong fabric for P>1 execution; P=1 retains MemoryHandler.
  * Each accepted read reserves a result slot through response consumption.
  * The optional dual-port layout partitions each tensor over P/2 shared arrays.
  * Banks choose the oldest requesting slot independently; only delivery is FIFO.
  */
class BankedActivationMemory(capacity: Int, parallelism: Int, dataWidth: Int, queueDepth: Int = 0, tagWidth: Int = 8,
                             dualPortActivation: Boolean = false, pipelining: Boolean = config.MemoryPipelining.enabled,
                             singleBuffer: Boolean = false, activationDepths: Option[(Int, Int)] = None, singleBufferDepth: Option[Int] = None) extends Module {
  require(parallelism > 0 && isPow2(parallelism))
  require(dataWidth > 0 && tagWidth > 0)
  require(!dualPortActivation || parallelism >= 2, "Dual-port activation layout requires P>=2")
  require(!singleBuffer || activationDepths.isEmpty)
  require(!singleBuffer || activationDepths.isEmpty)
  require(singleBuffer || singleBufferDepth.isEmpty)
  private val (depthA, depthB) = activationDepths.getOrElse((capacity, capacity))
  private val bufferDepths = if (singleBuffer) Seq(singleBufferDepth.getOrElse(capacity)) else Seq(depthA, depthB)
  require(bufferDepths.forall(depth => depth > 0 && depth <= capacity))
  private val buffers = bufferDepths.size
  val bankCount = if (dualPortActivation) parallelism / 2 else parallelism
  val banking = ActivationBanking(capacity, bankCount)
  private val bufferBanking = bufferDepths.map(ActivationBanking(_, bankCount))
  // Contiguous lane halves use separate ports: lane b and lane b+P/2 can
  // access bank b together. A port arbitrates matching lanes oldest-first.
  val slots: Int = if (queueDepth == 0) math.max(4, 2 * parallelism) else queueDepth
  val pipelinePlan = config.MemoryPipelining.plan(pipelining, parallelism, bankCount, slots, capacity, dataWidth)
  println(s"Activation memory: P=$parallelism banks=$bankCount slots=$slots depths=${bufferDepths.mkString("/")} words pipelining=$pipelining $pipelinePlan")
  require(slots > 0 && isPow2(slots), "Transaction slots must be a positive power of two")
  private val slotCountWidth = math.max(1, log2Ceil(slots + 1))
  val io = IO(new BankedActivationIO(capacity, parallelism, dataWidth, tagWidth))
  val banks = withReset(reset.asBool || io.restart) {
    if (dualPortActivation) Seq.empty[Seq[ActivationBank]] else Seq.tabulate(buffers, parallelism) { (buffer, bank) =>
      val memory = Module(new ActivationBank(bufferBanking(buffer).depths(bank), dataWidth))
      memory.suggestName(s"memory${if (buffer == 0) "A" else "B"}_bank_$bank")
      memory
    }
  }
  // Two ports share each partition; no tensor or partition is copied per lane.
  val dualBanks = if (dualPortActivation) Seq.tabulate(buffers, bankCount) { (buffer, bank) =>
    val memory = Module(new DualPortRAM(SInt(dataWidth.W), bufferBanking(buffer).depths(bank) max 1, useFpgaRam = true))
    memory.suggestName(s"memory${if (buffer == 0) "A" else "B"}_dual_$bank")
    memory
  } else Seq.empty[Seq[DualPortRAM[SInt]]]
  val traffic = if (Profiling.enabled) Some(IO(Output(new Bundle {
    val reads = UInt(log2Ceil(parallelism + 1).W)
    val writes = UInt(log2Ceil(parallelism + 1).W)
  }))) else None
  withReset(reset.asBool || io.restart) {
    val running = !reset.asBool && !io.restart
    val sourceIsB = RegInit(false.B)
    val sourceFull = RegInit(false.B)
    val active = RegInit(false.B)
    val loading = RegInit(false.B)
    val completed = RegInit(false.B)
    completed := false.B
    io.sourceIsB := sourceIsB
    io.sourceFull := sourceFull
    io.writeActive := active
    io.completed := completed && running

    val reads = Module(new BankedReadEngine(banking, parallelism, dataWidth, slots, tagWidth,
      dualPortActivation, pipelinePlan, singleBuffer))
    val writes = Module(new BankedWriteEngine(banking, parallelism, dataWidth, slots,
      dualPortActivation, pipelinePlan))
    reads.io.read <> io.read
    io.response <> reads.io.response
    writes.io.write <> io.write
    reads.io.running := running
    reads.io.acceptEnabled := sourceFull && (!active || (!loading && !writes.io.finalQueued))
    reads.io.sourceIsB := sourceIsB
    writes.io.running := running
    writes.io.active := active
    writes.io.begin := io.configure.fire
    writes.io.length := io.configure.bits.length

    val readCount = reads.io.count
    val writeCount = writes.io.count
    io.readBusy := readCount =/= 0.U
    io.enqueued := writes.io.enqueued
    io.committed := writes.io.committed

    // Return both buffer outputs so the read engine can select using the
    // source captured at issue, alongside the slot and lane mask.
    for (port <- 0 until parallelism) {
      if (dualPortActivation) {
        val a = dualBanks(0)(port / 2).io
        val b = dualBanks(if (singleBuffer) 0 else 1)(port / 2).io
        reads.io.dataFromA(port) := (if (port % 2 == 0) a.q_a else a.q_b)
        reads.io.dataFromB(port) := (if (port % 2 == 0) b.q_a else b.q_b)
        reads.io.validFromA(port) := true.B
        reads.io.validFromB(port) := true.B
      } else {
        reads.io.dataFromA(port) := banks(0)(port).io.readData
        reads.io.dataFromB(port) := banks(if (singleBuffer) 0 else 1)(port).io.readData
        reads.io.validFromA(port) := banks(0)(port).io.readValid
        reads.io.validFromB(port) := banks(if (singleBuffer) 0 else 1)(port).io.readValid
      }
    }
    for (buffer <- 0 until buffers; bank <- 0 until parallelism) {
      val isSource = sourceIsB === (buffer == 1).B
      val isDestination = if (singleBuffer) true.B else Mux(loading, (buffer == 0).B, !isSource)
      val depth = bufferDepths(buffer)
      if (depth < capacity) {
        when(reads.io.readEnable(bank) && isSource) {
          assert(reads.io.address(bank) < depth.U, "Read address exceeds buffer depth")
        }
        when(writes.io.writeEnable(bank) && isDestination) {
          assert(writes.io.address(bank) < depth.U, "Write address exceeds buffer depth")
        }
      }
      if (dualPortActivation) {
        val memory = dualBanks(buffer)(bank / 2)
        val writing = writes.io.writeEnable(bank) && isDestination
        val address = banking.row(Mux(writing, writes.io.address(bank), reads.io.address(bank)))
        if (bank % 2 == 0) {
          memory.io.en_a := (reads.io.readEnable(bank) && isSource) || writing
          memory.io.addr_a := address
          memory.io.data_a := writes.io.data(bank)
          memory.io.wren_a := writing
        } else {
          memory.io.en_b := (reads.io.readEnable(bank) && isSource) || writing
          memory.io.addr_b := address
          memory.io.data_b := writes.io.data(bank)
          memory.io.wren_b := writing
        }
      } else {
        val memory = banks(buffer)(bank)
        memory.io.readEnable := reads.io.readEnable(bank) && isSource
        memory.io.readRow := banking.row(reads.io.address(bank))
        memory.io.writeEnable := writes.io.writeEnable(bank) && isDestination
        memory.io.writeRow := banking.row(writes.io.address(bank))
        memory.io.writeData := writes.io.data(bank)
      }
    }
    traffic.foreach { t =>
      t.reads := PopCount(reads.io.readEnable)
      t.writes := PopCount(writes.io.writeEnable)
    }

    io.configure.ready := running && !active && readCount === 0.U && writeCount === 0.U &&
      (if (singleBuffer) io.configure.bits.load else Mux(io.configure.bits.load, !sourceFull, sourceFull))
    when(io.configure.fire) {
      val destinationDepth = if (singleBuffer) bufferDepths.head.U else Mux(io.configure.bits.load || sourceIsB, depthA.U, depthB.U)
      assert(io.configure.bits.length > 0.U && io.configure.bits.length <= destinationDepth,
        "Tensor length exceeds destination buffer depth")
      if (singleBuffer) {
        assert(io.configure.bits.load, "Single-buffer storage only accepts complete replacement fills")
        sourceFull := false.B
      }
      active := true.B
      loading := io.configure.bits.load
    }
    val fillComplete = running && active && writes.io.writesDone && writeCount === 0.U && readCount === 0.U
    writes.io.finish := fillComplete
    when(fillComplete) {
      active := false.B
      completed := true.B
      sourceFull := true.B
      sourceIsB := (if (singleBuffer) false.B else Mux(loading, false.B, !sourceIsB))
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
