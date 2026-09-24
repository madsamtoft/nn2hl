package memory

import chisel3._
import chisel3.util._
import stream.TensorTransfer

class TensorMemory(numElements: Int, parallelism: Int, dataWidth: Int) extends Module {
  require(numElements > 0)
  require(parallelism > 0)
  require(dataWidth > 0)
  private val depth = (numElements + parallelism - 1) / parallelism
  private val wordAddressWidth = math.max(1, log2Ceil(depth))
  private val offsetWidth = math.max(1, log2Ceil(parallelism))
  private val countWidth = math.max(1, log2Ceil(numElements + 1))

  val io = IO(new Bundle {
    val write = Flipped(Decoupled(new TensorTransfer(parallelism, dataWidth)))
    val read = Flipped(new TensorMemoryReadIO(parallelism, numElements, dataWidth))
  })

  /* Each RAM contains a complete copy of the tensor.
   *    Port A: Broadcast write from TensorTransfer.
   *    Port B: Independent read for one consumer lane.
   * P RAM copies therefore allow: P reads/cycle + 1 incoming TensorTransfer/cycle.
   */
  val memories = Seq.fill(parallelism) { Module(new DualPortRAM(Vec(parallelism, SInt(dataWidth.W)), depth)) }

  /* Write state:
   *    writtenElements acts as the validity frontier:
   *      [0, writtenElements]     = available
   *      [writtenElements, N]     = not written yet
   */
  private val writeAddress = RegInit(0.U(wordAddressWidth.W))
  private val writtenElements = RegInit(0.U(countWidth.W))
  private val writeComplete = RegInit(false.B)

  /* The consumer may theoretically finish before the producer has received the final transfer.
   * The storage can only be reused once both sides are finished.
   */
  private val consumerReleased = RegInit(false.B)

  io.write.ready := !writeComplete

  private val writeFire = io.write.fire
  private val validCount = PopCount(io.write.bits.laneValid)
  private val nextWrittenElements = writtenElements + validCount


  // Broadcast every accepted TensorTransfer to all RAM copies.
  for (ram <- memories) {
    ram.io.data_a := io.write.bits.data
    ram.io.addr_a := writeAddress
    ram.io.wren_a := writeFire
  }

  /* Check whether all requested scalar addresses have already passed the write frontier.
   *
   * Disabled lanes do not participate in the check. This is useful for convolution padding:
   * a disabled lane will simply return zero.
   */
  val laneAvailable = Wire(Vec(parallelism, Bool()))

  for (lane <- 0 until parallelism) {
    laneAvailable(lane) := !io.read.enable(lane) || io.read.address(lane) < writtenElements
  }

  io.read.ready := laneAvailable.asUInt.andR && !consumerReleased
  val readFire = io.read.request && io.read.ready

  /* Scalar tensor addresses are converted here into:
   *    physical RAM word address
   *    element offset within the wide RAM word
   */
  val offsetReg = Reg(Vec(parallelism, UInt(offsetWidth.W)))
  val laneEnableReg = RegInit(VecInit(Seq.fill(parallelism)(false.B)))

  for (lane <- 0 until parallelism) {
    val logicalAddress = io.read.address(lane)
    val wordAddress = logicalAddress / parallelism.U
    val wordOffset = logicalAddress % parallelism.U
    val ram = memories(lane)

    // Port B is permanently the read port for this lane.
    ram.io.data_b := 0.U.asTypeOf(ram.io.data_b)
    ram.io.addr_b := wordAddress
    ram.io.wren_b := false.B

    // Store the offset alongside the synchronous RAM request.
    when(readFire) {
      offsetReg(lane) := wordOffset
      laneEnableReg(lane) := io.read.enable(lane)
    }
  }

  // DualPortRAM has one-cycle synchronous read latency.
  val responseValid = RegNext(readFire, false.B)

  for (lane <- 0 until parallelism) {
    val selected = memories(lane).io.q_b(offsetReg(lane))
    io.read.data(lane) := Mux(responseValid && laneEnableReg(lane), selected, 0.S(dataWidth.W))
  }

  // Validate incoming TensorTransfer formatting.
  when(writeFire) {
    assert(io.write.bits.laneValid.asUInt.orR, "TensorTransfer must contain at least one valid element")


    for (lane <- 1 until parallelism) {
      assert(!io.write.bits.laneValid(lane) || io.write.bits.laneValid(lane - 1), "TensorTransfer laneValid must be contiguous")
    }

    when(io.write.bits.last) {
      assert(nextWrittenElements === numElements.U, "Final TensorTransfer does not complete the tensor")
    }.otherwise {
      assert(io.write.bits.laneValid.asUInt.andR, "Only the final TensorTransfer may be partial")
      assert(nextWrittenElements < numElements.U, "TensorTransfer exceeded tensor size without last asserted")
    }
  }

  // Logical read requests must stay inside the tensor.
  when(io.read.request) {
    for (lane <- 0 until parallelism) {
      when(io.read.enable(lane)) {
        assert(io.read.address(lane) < numElements.U, "TensorMemory read address outside tensor")
      }
    }
  }

  // Advance the write frontier.
  when(writeFire) {
    writtenElements := nextWrittenElements
    when(io.write.bits.last) {
      writeComplete := true.B
    }.otherwise {
      writeAddress := writeAddress + 1.U
    }
  }

  // Remember when the consumer is finished.
  when(io.read.release) {
    consumerReleased := true.B
  }

  /* Memory can be recycled only after both producer and consumer
   * have finished with the current tensor.
   *
   * Including the current-cycle signals allows release and the
   * final write to occur in the same cycle.
   */
  val producerDone = writeComplete || (writeFire && io.write.bits.last)
  val consumerDone = consumerReleased || io.read.release

  when(producerDone && consumerDone) {
    writeAddress := 0.U
    writtenElements := 0.U
    writeComplete := false.B
    consumerReleased := false.B
  }
}