import chisel3._
import chisel3.util.log2Ceil

import bundles._
import model.NetworkCompiler.NetworkPlan

class GeneratedNetworkTop(
  plan: NetworkPlan
) extends Module {

  require(
    plan.convolutions.nonEmpty,
    "GeneratedNetworkTop requires at least one convolution"
  )

  // --------------------------------------------------
  // Activation memory sizing
  // --------------------------------------------------

  private val memSize =
    math.max(8, plan.activationMemorySize)

  private val addrWidth =
    math.max(1, log2Ceil(memSize))

  // --------------------------------------------------
  // IO
  // --------------------------------------------------

  val io = IO(new Bundle {

    // Start the complete network.
    val start = Input(Bool())

    // Network status.
    val busy = Output(Bool())
    val done = Output(Bool())

    /*
     * Activation-memory ownership:
     *
     * true:
     *   external/testbench controls activation memory
     *
     * false:
     *   TopConvMAC controls activation memory
     */
    val memoryAccess = Input(Bool())

    // External access to the two activation banks.
    val memBlock0IO =
      new MemoryBlockIOBundle(32, addrWidth)

    val memBlock1IO =
      new MemoryBlockIOBundle(32, addrWidth)

    // Temporary debug outputs.
    val debugResultValid =
      Output(Bool())

    val debugResult =
      Output(SInt(32.W))

    val debugResultAddress =
      Output(UInt(32.W))
  })

  // --------------------------------------------------
  // Hardware blocks
  // --------------------------------------------------

  val top =
    Module(
      new Top(plan.layers)
    )

  val controller =
    Module(
      new NetworkController(
        plan.convolutions.length
      )
    )

  val weightMemory =
    Module(
      new WeightMemory(
        plan.weights
      )
    )

  // --------------------------------------------------
  // External activation-memory access
  // --------------------------------------------------

  /*
   * IMPORTANT:
   *
   * This must only be assigned once.
   *
   * During preload/readback:
   *   io.memoryAccess = true
   *
   * During convolution:
   *   io.memoryAccess = false
   */
  top.io.memoryAccess :=
    io.memoryAccess

  top.io.memBlock0IO <>
    io.memBlock0IO

  top.io.memBlock1IO <>
    io.memBlock1IO

  // --------------------------------------------------
  // Static model tables
  // --------------------------------------------------

  /*
   * Bias for each convolution.
   *
   * These become constants in the generated hardware.
   */
  val biases =
    VecInit(
      plan.convolutions.map { op =>
        op.bias.S(32.W)
      }
    )

  /*
   * Base address of each convolution's weights
   * inside the combined weight memory.
   */
  val weightBases =
    VecInit(
      plan.convolutions.map { op =>
        op.weightBase.U(32.W)
      }
    )

  // --------------------------------------------------
  // External control -> NetworkController
  // --------------------------------------------------

  controller.io.startInference :=
    io.start

  // --------------------------------------------------
  // Top status -> NetworkController
  // --------------------------------------------------

  controller.io.topBusy :=
    top.io.busy

  controller.io.topFinish :=
    top.io.finish

  controller.io.topLoaded :=
    top.io.loaded

  // --------------------------------------------------
  // NetworkController -> Top
  // --------------------------------------------------

  top.io.layerIndex :=
    controller.io.layerIndex

  top.io.load :=
    controller.io.load

  top.io.start :=
    controller.io.start

  top.io.sourceBank :=
    controller.io.sourceBank

  // --------------------------------------------------
  // Per-layer bias
  // --------------------------------------------------

  top.io.bias :=
    biases(
      controller.io.layerIndex
    )

  // --------------------------------------------------
  // Top <-> WeightMemory
  // --------------------------------------------------

  /*
   * TopConvMAC generates a weight address relative
   * to the beginning of the current convolution.
   *
   * The compiled plan stores all layer weights in
   * one combined memory, so add the current layer's
   * base address here.
   */
  val activeWeightBase =
    weightBases(
      controller.io.layerIndex
    )

  weightMemory.io.readEnable :=
    top.io.weightReadEnable

  weightMemory.io.readAddress :=
    activeWeightBase +
      top.io.weightAddress

  top.io.weight :=
    weightMemory.io.readData

  // --------------------------------------------------
  // Debug
  // --------------------------------------------------

  /*
   * These signals are useful while building the
   * integration test.
   *
   * They can be removed later.
   */
    io.debugResultValid :=
      top.io.dataValid

    io.debugResult :=
      top.io.dataOut

    io.debugResultAddress :=
      top.io.resultAddress

  // --------------------------------------------------
  // External status
  // --------------------------------------------------

  io.busy :=
    controller.io.busy

  io.done :=
    controller.io.done
}