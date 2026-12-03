package memory

import chisel3._
import chisel3.util._

/** Physical A/B activation storage behind the banked read and write engines.
  * Each buffer holds P scalar banks, or P/2 true dual-port banks where lane
  * port p uses port A (even p) or B (odd p) of bank p/2. Reads and writes are
  * routed per port: reads only to the source buffer, writes only to the
  * destination. Both buffers' outputs are returned so the read engine can
  * select with the source captured at issue. No tensor is copied per lane.
  */
private[memory] class BankedActivationStorage(banking: ActivationBanking, parallelism: Int, dataWidth: Int,
                                              dualPortActivation: Boolean, singleBuffer: Boolean) extends Module {
  private val buffers = if (singleBuffer) 1 else 2
  private val bankCount = banking.parallelism
  private val addressWidth = math.max(1, log2Ceil(banking.capacity))
  require(bankCount == (if (dualPortActivation) parallelism / 2 else parallelism))

  val io = IO(new Bundle {
    val sourceIsB = Input(Bool())
    // Destination buffer of the active fill; ignored with a single buffer.
    val writeToB = Input(Bool())
    val readEnable = Input(Vec(parallelism, Bool()))
    val readAddress = Input(Vec(parallelism, UInt(addressWidth.W)))
    val writeEnable = Input(Vec(parallelism, Bool()))
    val writeAddress = Input(Vec(parallelism, UInt(addressWidth.W)))
    val writeData = Input(Vec(parallelism, SInt(dataWidth.W)))
    val dataFromA = Output(Vec(parallelism, SInt(dataWidth.W)))
    val dataFromB = Output(Vec(parallelism, SInt(dataWidth.W)))
    val validFromA = Output(Vec(parallelism, Bool()))
    val validFromB = Output(Vec(parallelism, Bool()))
  })

  private def bufferName(buffer: Int) = if (buffer == 0) "A" else "B"
  private def lastBuffer = buffers - 1

  // Two ports share each partition; contiguous lane halves use separate ports.
  val dualBanks = if (dualPortActivation) Seq.tabulate(buffers, bankCount) { (buffer, bank) =>
    val memory = Module(new DualPortRAM(SInt(dataWidth.W), banking.depths(bank) max 1, useFpgaRam = true))
    memory.suggestName(s"memory${bufferName(buffer)}_dual_$bank")
    memory
  } else Seq.empty[Seq[DualPortRAM[SInt]]]
  val banks = if (dualPortActivation) Seq.empty[Seq[ActivationBank]] else Seq.tabulate(buffers, parallelism) { (buffer, bank) =>
    val memory = Module(new ActivationBank(banking.depths(bank), dataWidth))
    memory.suggestName(s"memory${bufferName(buffer)}_bank_$bank")
    memory
  }

  if (dualPortActivation) {
    for (port <- 0 until parallelism) {
      val a = dualBanks(0)(port / 2).io
      val b = dualBanks(lastBuffer)(port / 2).io
      io.dataFromA(port) := (if (port % 2 == 0) a.q_a else a.q_b)
      io.dataFromB(port) := (if (port % 2 == 0) b.q_a else b.q_b)
      io.validFromA(port) := true.B
      io.validFromB(port) := true.B
    }
    for (buffer <- 0 until buffers; port <- 0 until parallelism) {
      val memory = dualBanks(buffer)(port / 2).io
      val (isSource, isDestination) = ownership(buffer)
      val writing = io.writeEnable(port) && isDestination
      val enable = (io.readEnable(port) && isSource) || writing
      val address = banking.row(Mux(writing, io.writeAddress(port), io.readAddress(port)))
      if (port % 2 == 0) {
        memory.en_a := enable
        memory.addr_a := address
        memory.data_a := io.writeData(port)
        memory.wren_a := writing
      } else {
        memory.en_b := enable
        memory.addr_b := address
        memory.data_b := io.writeData(port)
        memory.wren_b := writing
      }
    }
  } else {
    for (port <- 0 until parallelism) {
      io.dataFromA(port) := banks(0)(port).io.readData
      io.dataFromB(port) := banks(lastBuffer)(port).io.readData
      io.validFromA(port) := banks(0)(port).io.readValid
      io.validFromB(port) := banks(lastBuffer)(port).io.readValid
    }
    for (buffer <- 0 until buffers; bank <- 0 until parallelism) {
      val memory = banks(buffer)(bank).io
      val (isSource, isDestination) = ownership(buffer)
      memory.readEnable := io.readEnable(bank) && isSource
      memory.readRow := banking.row(io.readAddress(bank))
      memory.writeEnable := io.writeEnable(bank) && isDestination
      memory.writeRow := banking.row(io.writeAddress(bank))
      memory.writeData := io.writeData(bank)
    }
  }

  private def ownership(buffer: Int): (Bool, Bool) = {
    val isB = (buffer == 1).B
    val isSource = io.sourceIsB === isB
    val isDestination = if (singleBuffer) true.B else io.writeToB === isB
    (isSource, isDestination)
  }
}
