package generator

import chisel3._
import chisel3.util.log2Ceil
import control.{Window, TraversalRequest}
import interfaces._
import model.QuantizedModel

/** One operation: read the stored input and write the complete result. */
class ExecutionStage(model: QuantizedModel, plan: StagePlan, parallelism: Int,
                     capacity: Int, storageWidth: Int) extends Module {
  val io = IO(new Bundle {
    val control = new ExecutionControl
    val memory = new TensorReadPort(parallelism, capacity, storageWidth)
    // Present only for convolution: the executor supplies the shared controller's tap.
    val window = if (plan.accessPattern.isInstanceOf[Window]) Some(new Bundle {
      val address = Input(UInt(math.max(1, log2Ceil(capacity)).W))
      val valid = Input(Bool())
      val padding = Input(Bool())
      val first = Input(Bool())
      val endGroup = Input(Bool())
      val last = Input(Bool())
      val advance = Output(Bool())
    }) else None
    val out = new TensorStreamPort(parallelism, plan.output.bitWidth)
  })
  private val active = RegInit(false.B)
  io.control.busy := active
  io.control.done := active && io.out.fire && io.out.bits.last
  when(io.control.start) {
    assert(!active, "Cannot start a busy operation")
    active := true.B
  }
  when(io.control.done) { active := false.B }

  private val (read, reading) = io.window match {
    case Some(window) =>
      require(parallelism == 1)
      val tap = Wire(new TraversalRequest(1, capacity, storageWidth))
      tap := 0.U.asTypeOf(tap)
      tap.address(0) := window.address
      tap.enable(0) := window.valid && !window.padding
      tap.laneValid(0) := window.valid
      tap.first := window.first
      tap.endGroup := window.endGroup
      tap.last := window.last
      val connected = MemoryConnections.readDescriptor(tap, io.control.start,
        io.memory, 1, storageWidth)
      window.advance := io.memory.fire
      connected
    case None => MemoryConnections.read(plan.accessPattern,
      io.control.start, io.memory, parallelism, capacity, storageWidth)
  }
  private val result = withReset(reset.asBool || !active) {
    val inputPort = Wire(new TraversalStreamPort(parallelism, plan.input.bitWidth))
    inputPort.valid := read.valid && active
    inputPort.bits := read.bits
    read.ready := inputPort.ready && active
    val input = TraversalTensor(inputPort, plan.input.shape, plan.input.bitWidth, parallelism)
    if (plan.hasMemoryOperator) {
      NodeBuilder.buildTraversalNode(model, plan.nodes.head.node, input, parallelism)
    } else {
      val port = Wire(new TensorStreamPort(parallelism, plan.input.bitWidth))
      port.valid := inputPort.valid
      inputPort.ready := port.ready
      port.bits.data := inputPort.bits.data
      port.bits.laneValid := inputPort.bits.laneValid
      port.bits.last := inputPort.bits.last
      NodeBuilder.buildStreamNode(plan.nodes.head.node,
        StreamTensor(port, plan.input.shape, plan.input.bitWidth, parallelism), parallelism)
    }
  }
  io.out.bits := result.port.bits
  io.out.valid := result.port.valid && active
  result.port.ready := io.out.ready && active
  when(io.control.done) {
    assert(!reading || (read.fire && read.bits.last),
      "Operation must consume its final input before completing")
  }
  StreamChecks.assertStable(io.out)
}
