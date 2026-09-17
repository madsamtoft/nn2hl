package operators

import chisel3._
import chisel3.util._
import bundles.ConvLayerConfigBundle
import helpers._
import operators.operatorHelper.MAC

/** Sequential streaming CHW cross-correlation MAC.
  *
  * The outer layer supplies one activation/weight pair at a time in:
  *
  *   oc -> oy -> ox -> ic -> ky -> kx
  *
  * order.
  *
  * For padding positions, the outer layer must provide activation = 0 while
  * still providing the corresponding kernel weight.
  *
  * A pair is consumed only when:
  *
  *   pairReady && activationValid && weightValid
  *
  * Results use signed 32-bit wrapping accumulation.
  *
  * `load` and `start` are accepted only while idle. If both are asserted,
  * `load` has priority.
  *
  * The result interface has no backpressure. A result is valid for one cycle.
  */
class ConvMAC extends Module {
  val io = IO(new Bundle {
    val info_i = Input(new ConvLayerConfigBundle)
    val info_o = Output(new ConvLayerConfigBundle)

    val load = Input(Bool())
    val loaded = Output(Bool())

    val start = Input(Bool())
    val busy = Output(Bool())
    val finish = Output(Bool())

    val pairReady = Output(Bool())

    val weightValid = Input(Bool())
    val weight = Input(SInt(8.W))

    val activationValid = Input(Bool())
    val activation = Input(SInt(8.W))

    val resultValid = Output(Bool())
    val result = Output(SInt(32.W))
  })

  val mac = Module(new MAC)

  val sIdle :: sCompute :: sEmit :: Nil = Enum(3)
  val state = RegInit(sIdle)

  val infoReg = RegInit(0.U.asTypeOf(new ConvLayerConfigBundle))
  val loadedReg = RegInit(false.B)

  // Output coordinates.
  val oc = RegInit(0.U(32.W))
  val oy = RegInit(0.U(32.W))
  val ox = RegInit(0.U(32.W))

  // Current input/kernel tap.
  val ic = RegInit(0.U(32.W))
  val ky = RegInit(0.U(32.W))
  val kx = RegInit(0.U(32.W))

  val accumulator = RegInit(0.U(32.W))
  val finishReg = RegInit(false.B)

  io.info_o := infoReg
  io.loaded := loadedReg
  io.busy := state =/= sIdle
  io.finish := finishReg
  io.pairReady := state === sCompute
  io.resultValid := state === sEmit
  io.result := accumulator

  // finish is a one-cycle pulse.
  finishReg := false.B

  val pairFire = io.pairReady && io.activationValid && io.weightValid

  mac.io.a := io.activation
  mac.io.b := io.weight
  mac.io.acc := accumulator

  // True while emitting the final output element.
  val lastOutput = oc === infoReg.outChannels - 1.U && oy === infoReg.outputHeight - 1.U && ox === infoReg.outputWidth - 1.U

  switch(state) {
    is(sIdle) {
      // Load has priority if load and start are asserted together.
      when(io.load) {
        infoReg := io.info_i
        loadedReg := true.B
      }.elsewhen(io.start && loadedReg) {
        /*
         * Zero-sized dimensions would cause the "- 1.U" terminal-count
         * comparisons to underflow.
         */
        assert(infoReg.inChannels > 0.U, "ConvMAC inChannels must be greater than zero")
        assert(infoReg.outChannels > 0.U, "ConvMAC outChannels must be greater than zero")
        assert(infoReg.kernelSize > 0.U, "ConvMAC kernelSize must be greater than zero" )
        assert(infoReg.outputWidth > 0.U,"ConvMAC outputWidth must be greater than zero")
        assert(infoReg.outputHeight > 0.U,"ConvMAC outputHeight must be greater than zero")
        oc := 0.U
        oy := 0.U
        ox := 0.U

        ic := 0.U
        ky := 0.U
        kx := 0.U
        accumulator := infoReg.bias
        state := sCompute
      }
    }

    is(sCompute) {
      when(pairFire) {
        accumulator := mac.io.out
        advanceTap()
      }
    }

    is(sEmit) {
      /*
       * resultValid is asserted throughout this state, so the current
       * accumulator value is presented for one complete cycle.
       */
      advanceOutput()
    }
  }
}