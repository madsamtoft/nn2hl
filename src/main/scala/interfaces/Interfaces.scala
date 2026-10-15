package interfaces

import chisel3._
import chisel3.util.log2Ceil
import config.Verification
import control.TraversalRequest

/** Producer-facing stream. Use Flipped(new StreamPort(...)) for a consumer.
  * A transfer occurs at a rising clock edge when valid && ready.
  * Once valid is asserted, the producer holds valid and all bits until transfer.
  * The producer must not wait for ready before presenting valid; ready may vary.
  * Reset cancels pending transfers. An explicit terminal abort requires reset
  * before reuse (for example TensorUartBridge.fault).
  * This Bundle declares wires, not buffering or enforcement logic.
  */
class StreamPort[T <: Data](gen: T) extends Bundle {
  val valid = Output(Bool())
  val ready = Input(Bool())
  val bits = Output(gen.cloneType)

  def fire: Bool = valid && ready
  def stalled: Bool = valid && !ready
}

/** One row-major tensor beat. Active lanes form a nonempty prefix from lane 0.
  * All non-final beats use every lane; only the last beat may be partial.
  * last marks the tensor's final beat and is consumed only when the port fires.
  */
class TensorBeat(parallelism: Int, dataWidth: Int) extends Bundle {
  require(parallelism > 0)
  require(dataWidth > 0)

  val data = Vec(parallelism, SInt(dataWidth.W))
  val laneValid = Vec(parallelism, Bool())
  val last = Bool()
}

class TensorStreamPort(parallelism: Int, dataWidth: Int) extends StreamPort[TensorBeat](new TensorBeat(parallelism, dataWidth))

/** Element-wise operators, reshape/flatten and model boundaries. */
class TensorStreamIO(parallelism: Int, inputWidth: Int, outputWidth: Int) extends Bundle {
  val in = Flipped(new TensorStreamPort(parallelism, inputWidth))
  val out = new TensorStreamPort(parallelism, outputWidth)
}

/** Reader-facing tensor memory interface. The memory uses Flipped(...).
  * request && ready accepts all enabled addresses together at the clock edge.
  * Hold request, address and enable until acceptance. The memory may service
  * bank conflicts while ready is low. dataValid marks the response exactly
  * one cycle after acceptance; ready is NOT a response-valid signal.
  * Consume/capture that response in the following cycle; it has no backpressure
  * and is not required to remain available later. Disabled lanes return zero.
  * Pulse release once all reads of the tensor are finished. The memory may
  * recycle its storage only after both release and the final write transfer.
  */
class TensorReadPort(parallelism: Int, elements: Int, dataWidth: Int) extends Bundle {
  require(parallelism > 0)
  require(elements > 0)
  require(dataWidth > 0)

  private val addressWidth = math.max(1, log2Ceil(elements))
  val request = Output(Bool())
  val address = Output(Vec(parallelism, UInt(addressWidth.W)))
  val enable = Output(Vec(parallelism, Bool()))
  val ready = Input(Bool())
  val data = Input(Vec(parallelism, SInt(dataWidth.W)))
  val dataValid = Input(Bool())
  val release = Output(Bool())

  def fire: Bool = request && ready
}

class TensorMemoryIO(parallelism: Int, elements: Int, dataWidth: Int, addressedWrites: Boolean = false) extends Bundle {
  val clear = Input(Bool())
  // Verification-only metadata describing the logical tensor size.
  // Keep stable between clear and the consumer's release.
  val length = if (Verification.enabled) Some(Input(UInt(math.max(1, log2Ceil(elements + 1)).W))) else None
  // Optional physical write address supplied by the window controller.
  private val layoutAddressBits = math.max(1, log2Ceil(elements))
  val writeLayout = if (addressedWrites) Some(Input(new Bundle {
    val enabled = Bool()
    val address = UInt(layoutAddressBits.W)
  })) else None
  val written = Output(UInt(math.max(1, log2Ceil(elements + 1)).W))
  val full = Output(Bool())
  val write = Flipped(new TensorStreamPort(parallelism, dataWidth))
  val read = Flipped(new TensorReadPort(parallelism, elements, dataWidth))
}

/** One input tensor load into shared activation storage. */
class ActivationLoadPort(parallelism: Int, dataWidth: Int) extends Bundle {
  val active = Input(Bool())
  val stream = Flipped(new TensorStreamPort(parallelism, dataWidth))
  val busy = Output(Bool())
}

/** Static destination-storage configuration selected when an execution stage starts. */
class ActivationWriteConfig(elements: Int) extends Bundle {
  private val countWidth = math.max(1, log2Ceil(elements + 1))
  val start = Input(Bool())
  val length = Input(UInt(countWidth.W))
  val addressed = Input(Bool())
}

/** Per-beat output transaction into the destination activation tensor. */
class ActivationWritePort(parallelism: Int, elements: Int, dataWidth: Int) extends Bundle {
  private val addressWidth = math.max(1, log2Ceil(elements))
  val stream = Flipped(new TensorStreamPort(parallelism, dataWidth))
  val address = Input(UInt(addressWidth.W))
  val completed = Output(Bool())
}

/** Traversal request and response at the shared activation-memory boundary.
  * `advance` reports acceptance of the request; `out` preserves the existing
  * one-cycle memory response and stream backpressure behavior.
  */
class ActivationReadPort(parallelism: Int, elements: Int, dataWidth: Int) extends Bundle {
  val start = Input(Bool())
  val request = Input(new TraversalRequest(parallelism, elements, dataWidth))
  val out = new TraversalStreamPort(parallelism, dataWidth)
  val advance = Output(Bool())
  val busy = Output(Bool())
}

/** Shared activation-memory ownership visible to the executor. */
class ActivationMemoryStatus extends Bundle {
  val sourceIsB = Output(Bool())
  val sourceFull = Output(Bool())
}

/** Stage starts on a pulse while idle; done pulses on its final output transfer. */
class ExecutionControl extends Bundle {
  val start = Input(Bool())
  val busy = Output(Bool())
  val done = Output(Bool())
}

class ExecutionStatus(stages: Int) extends Bundle {
  val busy = Bool()
  val done = Bool()
  val stage = UInt(math.max(1, log2Ceil(stages max 1)).W)
  val sourceIsB = Bool()
  val stageStarted = Bool()
  val stageFinished = Bool()
}

class ModelExecutionIO(parallelism: Int, inputWidth: Int, outputWidth: Int, stages: Int) extends Bundle {
  val in = Flipped(new TensorStreamPort(parallelism, inputWidth))
  val out = new TensorStreamPort(parallelism, outputWidth)
  val status = Output(new ExecutionStatus(stages))
}

/** Arithmetic input: laneValid identifies result lanes, including padding lanes.
  * first/endGroup delimit a reduction group (window or dot product); last marks
  * the final beat of the complete traversal, including all repeated passes.
  * Partial beats may occur at every group boundary, unlike a TensorStreamPort.
  */
class TraversalBeat(parallelism: Int, dataWidth: Int) extends TensorBeat(parallelism, dataWidth) {
  val first = Bool()
  val endGroup = Bool()
}

class TraversalStreamPort(parallelism: Int, dataWidth: Int) extends StreamPort[TraversalBeat](new TraversalBeat(parallelism, dataWidth))

class TraversalOperatorIO(parallelism: Int, inputWidth: Int, outputWidth: Int) extends Bundle {
  val in = Flipped(new TraversalStreamPort(parallelism, inputWidth))
  val out = new TensorStreamPort(parallelism, outputWidth)
}

/** Scalar ROM-response boundary, not a request queue. For each accepted active
  * operand, supply its weight in the following cycle and its bias when first.
  * Responses need not survive stalls: Conv captures them when frozen; Linear
  * captures them on its consume clock. A feeder must reserve/fetch parameters
  * before presenting an operand if it cannot guarantee this response timing.
  */
class ScalarParameterResponse(weightWidth: Int, biasWidth: Int) extends Bundle {
  val weight = SInt(weightWidth.W)
  val bias = SInt(biasWidth.W)
}

/** Linear's existing local consume event. Address generation stays outside the
  * arithmetic operator; feature is a reduction position, not an output identity.
  * last is meaningful on valid and denotes the lane-local final reduction.
  */
class LinearParameterProgress(features: Int) extends Bundle {
  val valid = Bool()
  val feature = UInt(math.max(1, log2Ceil(features)).W)
  val last = Bool()
}

/** Legacy raw-memory adapter IO, retained for independently usable TensorReader. */
class MemoryOperatorIO(parallelism: Int, elements: Int, inputWidth: Int, outputWidth: Int) extends Bundle {
  val in = new TensorReadPort(parallelism, elements, inputWidth)
  val out = new TensorStreamPort(parallelism, outputWidth)
}

/** Serialized tensor byte; last marks the final byte of the tensor. */
class TensorUartByte extends Bundle {
  val data = UInt(8.W)
  val last = Bool()
}

/** Optional checks to instantiate inside a clocked module or test harness.
  * Use abort only for an explicit transaction-abort signal, never ordinary stalls.
  */
object StreamChecks {
  def assertStable[T <: Data](port: StreamPort[T], abort: Bool = false.B): Unit = Verification {
    val wasStalled = RegNext(port.stalled && !abort, false.B)
    val previousBits = chisel3.util.RegEnable(port.bits.asUInt, port.stalled)
    when(wasStalled && !abort) {
      assert(port.valid, "Stream valid was withdrawn while stalled")
      assert(port.bits.asUInt === previousBits, "Stream payload changed while stalled")
    }
  }
}
