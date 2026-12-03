package control

import chisel3._
import chisel3.util.{MuxCase, log2Ceil}
import control.TraversalMath.{counterWidth, addConstant, packets}

/** Internal descriptor: activation addresses never leave the layer for an operator. */
class TraversalRequest(parallelism: Int, capacity: Int, dataWidth: Int) extends Bundle {
  val address = Vec(parallelism, UInt(counterWidth(capacity).W))
  val enable = Vec(parallelism, Bool())
  val laneValid = Vec(parallelism, Bool())
  val first = Bool()
  val endGroup = Bool()
  val last = Bool()
  val paddingValue = SInt(dataWidth.W)
}

class TraversalIO(parallelism: Int, capacity: Int, dataWidth: Int, physicalLayout: Boolean = false) extends Bundle {
  val inputLayout = if (physicalLayout) Some(Input(new ReadLayout(capacity))) else None
  val start = Input(Bool())
  // the layer pulses this once when memory accepts the current address.
  // Accepted-request metadata is captured separately before these counters advance.
  val advance = Input(Bool())
  val request = Output(new TraversalRequest(parallelism, capacity, dataWidth))
}

private[control] object TraversalMath {
  def counterWidth(elements: Int): Int = math.max(1, log2Ceil(elements))

  /** Constant addition in the register's width, including negative corrections.
    * Padding addresses may wrap internally; only valid coordinates are enabled.
    * Scala BigInt arithmetic here is elaboration-time arithmetic, not wide RTL.
    */
  def addConstant(value: UInt, delta: BigInt): UInt = {
    val width = value.getWidth
    val modulus = BigInt(1) << width
    val increment = ((delta % modulus) + modulus) % modulus
    if (increment == 0) value else value + increment.U(width.W)
  }

  def packets(elements: Int, lanes: Int): Int = ((elements.toLong + lanes - 1) / lanes).toInt
}


/** Registered activation addresses; runtime updates use only constant additions. */
class SequentialTraversal(p: Sequential, parallelism: Int, capacity: Int, dataWidth: Int,
                          physicalLayout: Boolean = false,
                          staticChannelStride: Option[Int] = None,
                          staticLayout: StorageLayout = StorageLayout.Packed) extends Module {
  require(parallelism > 0 && capacity >= p.elements && dataWidth > 0)
  require(!(physicalLayout && staticChannelStride.nonEmpty), "A traversal uses either a dynamic or a static physical layout")
  staticChannelStride.foreach { stride =>
    require(p.shape.length > 1, "A statically spaced tensor must have channel and element dimensions")
    require(stride >= p.shape.tail.product, "Physical channel stride must cover one logical channel")
  }
  require(staticLayout == StorageLayout.Packed || (!physicalLayout && staticChannelStride.isEmpty),
    "A traversal uses one physical layout description")
  private val blocks = staticLayout match {
    case StorageLayout.Packed => staticChannelStride.map(p.shape.tail.product -> _)
    case StorageLayout.ChannelSpaced(elements, stride) => Some(elements -> stride)
  }
  blocks.foreach { case (elements, stride) =>
    require(p.elements % elements == 0, "Physical blocks must cover the complete tensor")
    require(BigInt(p.elements / elements - 1) * stride + elements <= capacity,
      "Physical tensor exceeds activation memory capacity")
  }
  val io = IO(new TraversalIO(parallelism, capacity, dataWidth, physicalLayout))
  private val addressWidth = counterWidth(capacity)
  private def physical(address: UInt): UInt = blocks match {
    case Some((channelElements, stride)) =>
      val channelGap = stride - channelElements
      if (channelGap == 0) address
      else {
        // Planned execution fixes the tensor geometry before elaboration.  Avoid
        // the generic runtime divide/remainder mapping at this memory boundary.
        val offset = MuxCase(0.U(addressWidth.W), (1 until p.elements / channelElements).reverse.map { channel =>
          (address >= (channel * channelElements).U) -> (channel * channelGap).U(addressWidth.W)
        })
        (address + offset)(addressWidth - 1, 0)
      }
    case None => io.inputLayout.map(ReadLayout.physical(address, _)).getOrElse(address)
  }
  io.request := 0.U.asTypeOf(io.request)

  if (blocks.exists { case (elements, stride) => stride > elements } &&
      parallelism == 1 && p.axis.isEmpty && p.passes == 1 && !p.finalFlatPass) {
    // Keep the original block boundaries after a logical Flatten/Reshape. Only
    // constant increments feed the address register; the RAM sees its output.
    val (elements, stride) = blocks.get
    val outputs = p.broadcastOutputs.getOrElse(1)
    val feature = RegInit(0.U(counterWidth(p.elements).W))
    val blockPosition = RegInit(0.U(counterWidth(elements).W))
    val address = RegInit(0.U(addressWidth.W))
    val output = RegInit(0.U(counterWidth(outputs).W))
    val end = feature === (p.elements - 1).U
    val blockEnd = blockPosition === (elements - 1).U
    io.request.address(0) := address
    io.request.enable(0) := true.B
    io.request.laneValid(0) := true.B
    io.request.first := feature === 0.U
    io.request.endGroup := end
    io.request.last := end && output === (outputs - 1).U
    when(io.advance) {
      feature := Mux(end, 0.U, addConstant(feature, 1))
      blockPosition := Mux(end || blockEnd, 0.U, addConstant(blockPosition, 1))
      address := Mux(end, 0.U, Mux(blockEnd,
        addConstant(address, BigInt(stride) - elements + 1), addConstant(address, 1)))
      when(end) { output := Mux(output === (outputs - 1).U, 0.U, addConstant(output, 1)) }
    }
    when(io.start) {
      feature := 0.U
      blockPosition := 0.U
      address := 0.U
      output := 0.U
    }
  } else p.broadcastOutputs match {
    case Some(outputs) =>
      // All active result lanes share one activation feature address.
      val addressReg = RegInit(0.U(addressWidth.W))
      val outputPackets = packets(outputs, parallelism)
      val outputPacketReg = RegInit(0.U(counterWidth(outputPackets).W))
      val laneValidReg = RegInit(VecInit((0 until parallelism).map(l => (l < outputs).B)))
      val end = addressReg === (p.elements - 1).U
      val lastOutput = outputPacketReg === (outputPackets - 1).U
      io.request.first := addressReg === 0.U
      io.request.endGroup := end
      io.request.last := end && lastOutput
      for (lane <- 0 until parallelism) {
        io.request.address(lane) := Mux(laneValidReg(lane), physical(addressReg), 0.U)
        io.request.enable(lane) := laneValidReg(lane)
        io.request.laneValid(lane) := laneValidReg(lane)
      }
      when(io.advance) {
        when(end) {
          addressReg := 0.U
          outputPacketReg := Mux(lastOutput, 0.U, addConstant(outputPacketReg, 1))
          for (lane <- 0 until parallelism) {
            val finalLane = lane < outputs - (outputPackets - 1) * parallelism
            val nextValid = if (outputPackets == 1) (lane < outputs).B else (lastOutput || outputPacketReg =/= (outputPackets - 2).U || finalLane.B)
            laneValidReg(lane) := nextValid
          }
        }.otherwise { addressReg := addConstant(addressReg, 1) }
      }
      when(io.start) {
        addressReg := 0.U
        outputPacketReg := 0.U
        for (lane <- 0 until parallelism) { laneValidReg(lane) := (lane < outputs).B }
      }

    case None =>
      val axisPackets = packets(p.axisSize, parallelism)
      val flatPackets = packets(p.elements, parallelism)
      val outerSize = p.elements / (p.axisSize * p.innerSize)
      val packetReg = RegInit(0.U(counterWidth(if (p.finalFlatPass) flatPackets else axisPackets).W))
      val innerReg = RegInit(0.U(counterWidth(p.innerSize).W))
      val outerReg = RegInit(0.U(counterWidth(outerSize).W))
      val passReg = RegInit(0.U(counterWidth(p.passes).W))
      val flatReg = RegInit(false.B)
      val groupBaseReg = RegInit(0.U(addressWidth.W))
      // Invalid lanes use a safe reset value and are always masked at the port.
      val addressReg = RegInit(VecInit((0 until parallelism).map(l => (if (l < p.axisSize) l * p.innerSize else 0).U(addressWidth.W))))
      val laneValidReg = RegInit(VecInit((0 until parallelism).map(l => (l < p.axisSize).B)))
      val end = Mux(flatReg, packetReg === (flatPackets - 1).U, packetReg === (axisPackets - 1).U)
      val innerLast = innerReg === (p.innerSize - 1).U
      val lastGroup = flatReg || (innerLast && outerReg === (outerSize - 1).U)
      val lastPass = passReg === (p.passes - 1).U
      // Move from (..., last-inner) to (next-outer, 0), skipping the axis span.
      val outerCorrection = BigInt(p.axisSize - 1) * p.innerSize + 1
      io.request.first := packetReg === 0.U
      io.request.endGroup := end
      io.request.last := end && lastGroup && lastPass
      for (lane <- 0 until parallelism) {
        io.request.address(lane) := Mux(laneValidReg(lane), physical(addressReg(lane)), 0.U)
        io.request.enable(lane) := laneValidReg(lane)
        io.request.laneValid(lane) := laneValidReg(lane)
      }

      // Mask for the *next* packet, without forming a live element index.
      def nextLaneValid(elements: Int, count: Int, lane: Int): Bool = {
        if (count == 1) (lane < elements).B
        else if (lane < elements - (count - 1) * parallelism) true.B
        else packetReg =/= (count - 2).U
      }

      when(io.advance) {
        when(end) {
          packetReg := 0.U
          when(lastGroup) {
            innerReg := 0.U
            outerReg := 0.U
            groupBaseReg := 0.U
            passReg := Mux(lastPass, 0.U, addConstant(passReg, 1))
            val enterFlat = if (p.finalFlatPass) !lastPass && passReg === (p.passes - 2).U else false.B
            flatReg := enterFlat
            for (lane <- 0 until parallelism) {
              addressReg(lane) := Mux(enterFlat, (if (lane < p.elements) lane else 0).U, (if (lane < p.axisSize) lane * p.innerSize else 0).U)
              laneValidReg(lane) := Mux(enterFlat, (lane < p.elements).B, (lane < p.axisSize).B)
            }
          }.otherwise {
            innerReg := Mux(innerLast, 0.U, addConstant(innerReg, 1))
            when(innerLast) { outerReg := addConstant(outerReg, 1) }
            groupBaseReg := Mux(innerLast, addConstant(groupBaseReg, outerCorrection), addConstant(groupBaseReg, 1))
            for (lane <- 0 until parallelism) {
              // Fold the lane offset into each constant: no base-update-plus-offset chain.
              addressReg(lane) := Mux(innerLast, addConstant(groupBaseReg, outerCorrection + BigInt(lane) * p.innerSize), addConstant(groupBaseReg, BigInt(1) + BigInt(lane) * p.innerSize))
              laneValidReg(lane) := (lane < p.axisSize).B
            }
          }
        }.otherwise {
          packetReg := addConstant(packetReg, 1)
          for (lane <- 0 until parallelism) {
            addressReg(lane) := Mux(flatReg, addConstant(addressReg(lane), parallelism), addConstant(addressReg(lane), BigInt(parallelism) * p.innerSize))
            laneValidReg(lane) := Mux(flatReg, nextLaneValid(p.elements, flatPackets, lane), nextLaneValid(p.axisSize, axisPackets, lane))
          }
        }
      }
      when(io.start) {
        packetReg := 0.U
        innerReg := 0.U
        outerReg := 0.U
        passReg := 0.U
        flatReg := false.B
        groupBaseReg := 0.U
        for (lane <- 0 until parallelism) {
          addressReg(lane) := (if (lane < p.axisSize) lane * p.innerSize else 0).U
          laneValidReg(lane) := (lane < p.axisSize).B
        }
      }
  }
}
