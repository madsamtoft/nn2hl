package memory

import chisel3._
import chisel3.util._
import interfaces.TensorMemoryIO
import config.Verification

/** One scalar RAM. Fill the complete tensor, then read one address at a time.
 * Packed writes use the stored-element counter. Convolution writes use the
 * physical address supplied by WindowControl. Reads always use physical addresses.
 */
class TensorMemory(capacity: Int, parallelism: Int, dataWidth: Int, addressedWrites: Boolean = false) extends Module {
  require(capacity > 0 && capacity < Int.MaxValue && dataWidth > 0)
  require(parallelism == 1, "Sequential TensorMemory supports one value per cycle")

  private val countWidth = math.max(1, log2Ceil(capacity + 1))

  val io = IO(new TensorMemoryIO(1, capacity, dataWidth, addressedWrites))
  val ram = SyncReadMem(capacity, SInt(dataWidth.W))

  private val written = RegInit(0.U(countWidth.W))
  private val complete = RegInit(false.B)
  private val clearing = io.clear || io.read.release
  private val writeAddress = WireDefault(written)
  io.writeLayout.foreach { layout => when(layout.enabled) { writeAddress := layout.address } }
  io.written := written
  io.full := complete

  io.write.ready := !complete && !clearing
  io.read.ready := complete && !clearing

  when(io.write.fire) {
    assert(io.write.bits.laneValid(0), "Write must contain one valid value")
    assert(writeAddress < capacity.U, "Output address exceeds memory capacity")

    val nextWritten = written + 1.U
    assert(nextWritten <= capacity.U, "Tensor writes exceed memory capacity")

    io.length.foreach {
      length => assert(nextWritten <= length, "Too many tensor values")
      assert(io.write.bits.last === (nextWritten === length), "Last must mark the final configured tensor value")
    }

    ram.write(writeAddress, io.write.bits.data(0))
    written := nextWritten
    when(io.write.bits.last) {
      complete := true.B
    }
  }

  private val readEnabled = io.read.fire && io.read.enable(0)
  private val readData = ram.read(io.read.address(0), readEnabled)
  private val responseEnabled = RegNext(readEnabled, false.B)

  // Clearing prevents new requests, but does not cancel an already accepted read.
  io.read.dataValid := RegNext(io.read.fire, false.B)
  io.read.data(0) := Mux(io.read.dataValid && responseEnabled, readData, 0.S)

  when(readEnabled) {
    assert(io.read.address(0) < capacity.U, "Read address exceeds memory capacity")
  }
  io.length.foreach { length =>assert(length > 0.U && length <= capacity.U, "Tensor length exceeds memory capacity") }

  when(clearing) {
    written := 0.U
    complete := false.B
  }
}