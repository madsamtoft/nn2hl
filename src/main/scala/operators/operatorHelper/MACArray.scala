package operators.operatorHelper

import chisel3._
import chisel3.util._

import operators.operatorHelper.StreamTypes._

class MACArray(parallelism: Int, dataWidth: Int, accWidth: Int) extends Module {
  require(parallelism > 0)
  require(dataWidth > 0)
  require(accWidth >= 2 * dataWidth)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new MACBeat(parallelism, dataWidth)))
    val out = Decoupled(new MACResult(parallelism, accWidth))
  })

  val idle :: accumulating :: captureResult :: outputValid :: Nil = Enum(4)
  val state = RegInit(idle)

  val macs = Seq.fill(parallelism) { Module(new MAC(dataWidth, accWidth)) }
  val resultReg = RegInit(0.U.asTypeOf(io.out.bits.data))
  val laneValidReg = RegInit(0.U.asTypeOf(io.out.bits.laneValid))

  io.in.ready := state === idle || state === accumulating
  io.out.valid := state === outputValid
  io.out.bits.data := resultReg
  io.out.bits.laneValid := laneValidReg

  for (lane <- 0 until parallelism) {
    val mac = macs(lane)
    mac.io.xInput := io.in.bits.x(lane)
    mac.io.yInput := io.in.bits.y(lane)
    mac.io.enable := io.in.fire && io.in.bits.laneValid(lane)
    mac.io.first := io.in.bits.first
  }

  when(io.in.fire && io.in.bits.first) {
    laneValidReg := io.in.bits.laneValid
  }

  // Controller
  switch(state) {
    is(idle) {
      // first beat starts a new packet
      when(io.in.fire) {
        // A new packet must begin with first asserted
        assert(io.in.bits.first, "MAC packet must begin with first asserted")
        when(io.in.bits.last) {
          // Single-beat packet: first = true, last = true
          state := captureResult
        }.otherwise {
          state := accumulating
        }
      }
    }

    // Continue accumulating packet
    is(accumulating) {
      when(io.in.fire) {
        assert(!io.in.bits.first, "first may only be asserted on the first beat of a MAC packet")
        when(io.in.bits.last) {
          state := captureResult
        }
      }
    }

    // MAC registers contain the complete accumulation
    // TODO: This state might be redundant
    is(captureResult) {
      for (lane <- 0 until parallelism) {
        resultReg(lane) := macs(lane).io.result
      }
      state := outputValid
    }

    // Hold result until consumed
    is(outputValid) {
      when(io.out.fire) {
        state := idle
      }
    }
  }
}