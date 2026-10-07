package generator

import chisel3._
import chisel3.util._
import control._
import interfaces._

/** Wiring elaborated inside a layer, not a separate hardware controller.
  * Present the synchronous RAM response directly. A holding register is used
  * only if the operator stalls. Model operations still execute sequentially.
  */
object MemoryConnections {
  def read(pattern: AccessPattern, start: Bool, memory: TensorReadPort,
           lanes: Int, capacity: Int, width: Int): (TraversalStreamPort, Bool) = {
    require(pattern.elements <= capacity)
    val descriptor = Wire(new TraversalRequest(lanes, capacity, width))
    descriptor := 0.U.asTypeOf(descriptor)
    val advance = Wire(Bool())

    def scalar(address: UInt, valid: Bool, padding: Bool,
               first: Bool, endGroup: Bool, last: Bool, fill: BigInt): Unit = {
      descriptor.address(0) := address
      descriptor.enable(0) := valid && !padding
      descriptor.laneValid(0) := valid
      descriptor.first := first
      descriptor.endGroup := endGroup
      descriptor.last := last
      descriptor.paddingValue := fill.S(width.W)
    }
    pattern match {
      case p: Window =>
        require(lanes == 1, "WindowControl currently uses one address at a time")
        val controller = Module(new WindowControl(WindowLimits(Seq(p)), capacity))
        WindowConfig.assign(controller.io.config, p)
        controller.io.start := start
        controller.io.advance := advance
        controller.io.outputAdvance := false.B
        scalar(controller.io.address, controller.io.valid, controller.io.padding,
          controller.io.first, controller.io.endGroup, controller.io.last, 0)
      case p: PoolWindow =>
        require(lanes == 1 && p.bitWidth <= width)
        val controller = Module(new PoolControl(p, capacity))
        controller.io.start := start
        controller.io.advance := advance
        scalar(controller.io.address, controller.io.valid, controller.io.padding,
          controller.io.first, controller.io.endGroup, controller.io.last,
          -(BigInt(1) << (p.bitWidth - 1)))
      case p: Sequential =>
        val controller = Module(new SequentialTraversal(p, lanes, capacity, width))
        controller.io.start := start
        controller.io.advance := advance
        descriptor := controller.io.request
    }
    val (out, busy) = readDescriptor(descriptor, start, memory, lanes, width)
    advance := memory.fire
    (out, busy)
  }

  /** Keep memory timing local, but allow an address controller shared by layers. */
  def readDescriptor(descriptor: TraversalRequest, start: Bool,
                     memory: TensorReadPort, lanes: Int, width: Int): (TraversalStreamPort, Bool) = {
    val fetching = RegInit(false.B)
    val pending = RegNext(memory.fire, false.B)
    val metadata = RegEnable(descriptor, memory.fire)
    val held = RegInit(false.B)
    val saved = Reg(new TraversalBeat(lanes, width))
    val response = Wire(new TraversalBeat(lanes, width))
    response.first := metadata.first
    response.endGroup := metadata.endGroup
    response.last := metadata.last
    response.laneValid := metadata.laneValid
    for (lane <- 0 until lanes) {
      response.data(lane) := Mux(metadata.laneValid(lane),
        Mux(metadata.enable(lane), memory.data(lane), metadata.paddingValue), 0.S)
    }
    val out = Wire(new TraversalStreamPort(lanes, width))
    out.valid := pending || held
    out.bits := Mux(held, saved, response)

    // The current response can be consumed as the next address is accepted.
    // If the consumer stalls, do not issue another read that could overwrite it.
    memory.request := fetching && !held && (!pending || out.ready)
    memory.address := descriptor.address
    memory.enable := descriptor.enable
    memory.release := false.B
    when(pending) { assert(memory.dataValid, "Expected the one-cycle RAM response") }
    when(pending && !out.ready) {
      assert(!held, "Cannot overwrite a held memory response")
      saved := response
      held := true.B
    }
    when(held && out.fire) { held := false.B }
    when(start) {
      assert(!fetching && !pending && !held, "Cannot restart a busy layer reader")
      fetching := true.B
    }.elsewhen(memory.fire && descriptor.last) { fetching := false.B }
    StreamChecks.assertStable(out)
    (out, fetching || pending || held)
  }
}
