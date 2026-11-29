package memory

import chisel3._
import chisel3.util.log2Ceil
import interfaces.StreamPort

/** Variable-latency read request packet, deliberately separate from TensorReadPort's
  * one-cycle-after-acceptance contract. Masks may be sparse. tag is caller-owned
  * metadata (for example an index into per-lane traversal descriptors).
  */
class BankedReadRequest(capacity: Int, lanes: Int, width: Int, tagWidth: Int) extends Bundle {
  val address = Vec(lanes, UInt(math.max(1, log2Ceil(capacity)).W))
  val enable = Vec(lanes, Bool())
  val laneValid = Vec(lanes, Bool())
  val padding = Vec(lanes, SInt(width.W))
  val tag = UInt(tagWidth.W)
}

/** Response packet carrying the values, lane mask, and tag for one read request. */
class BankedReadResponse(lanes: Int, width: Int, tagWidth: Int) extends Bundle {
  val data = Vec(lanes, SInt(width.W))
  val laneValid = Vec(lanes, Bool())
  val tag = UInt(tagWidth.W)
}

/** Write packet whose enabled destinations must be distinct across the configured tensor fill.
  * last closes the write stream; enqueue is not a physical commit.
  */
class BankedWriteRequest(capacity: Int, lanes: Int, width: Int) extends Bundle {
  val address = Vec(lanes, UInt(math.max(1, log2Ceil(capacity)).W))
  val enable = Vec(lanes, Bool())
  val data = Vec(lanes, SInt(width.W))
  val last = Bool()
}

class BankedActivationIO(capacity: Int, lanes: Int, width: Int, tagWidth: Int) extends Bundle {
  private val countWidth = math.max(1, log2Ceil(capacity + 1))
  // Restart cancels transactions and ownership metadata, never clears the RAMs.
  val restart = Input(Bool())
  val configure = Flipped(new StreamPort(new Bundle {
    val load = Bool() // initial fill of A; otherwise fill the opposite buffer
    val length = UInt(countWidth.W)
  }))
  val write = Flipped(new StreamPort(new BankedWriteRequest(capacity, lanes, width)))
  val read = Flipped(new StreamPort(new BankedReadRequest(capacity, lanes, width, tagWidth)))
  val response = new StreamPort(new BankedReadResponse(lanes, width, tagWidth))
  val sourceIsB = Output(Bool())
  val sourceFull = Output(Bool())
  val writeActive = Output(Bool())
  val readBusy = Output(Bool())
  val enqueued = Output(UInt(countWidth.W))
  val committed = Output(UInt(countWidth.W))
  // Pulses after all writes commit and all accepted reads have been delivered.
  // A load establishes A as source; a stage fill swaps whole-buffer ownership.
  val completed = Output(Bool())
}
