import chisel3._
import model.NetworkCompiler.NetworkPlan

class GeneratedNetworkTop(
  plan: NetworkPlan
) extends Module {

  require(plan.convolutions.nonEmpty)

    val io = IO(new Bundle {
    val start = Input(Bool())
    val busy  = Output(Bool())
    val done  = Output(Bool())

    // External activation memory access
    val memoryAccess = Input(Bool())

    val memBlock0IO =
        new MemoryBlockIOBundle(32, addrWidth)

    val memBlock1IO =
        new MemoryBlockIOBundle(32, addrWidth)
    })

  // --------------------------------------------------
  // Hardware blocks
  // --------------------------------------------------

  val top = Module( new Top(plan.layers))

    top.io.memoryAccess := io.memoryAccess

    top.io.memBlock0IO <> io.memBlock0IO
    top.io.memBlock1IO <> io.memBlock1IO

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
  // Constant model tables
  // --------------------------------------------------

  val biases =
    VecInit(
      plan.convolutions.map {
        op =>
          op.bias.S(32.W)
      }
    )

  val weightBases =
    VecInit(
      plan.convolutions.map {
        op =>
          op.weightBase.U(32.W)
      }
    )

  // --------------------------------------------------
  // Controller <-> Top
  // --------------------------------------------------

  controller.io.startInference :=
    io.start

  controller.io.topBusy :=
    top.io.busy

  controller.io.topFinish :=
    top.io.finish

  controller.io.topLoaded :=
    top.io.loaded

  top.io.layerIndex :=
    controller.io.layerIndex

  top.io.load :=
    controller.io.load

  top.io.start :=
    controller.io.start

  top.io.sourceBank :=
    controller.io.sourceBank

  top.io.bias :=
    biases(controller.io.layerIndex)

  // During execution the controller owns memory.
  top.io.memoryAccess :=
    false.B

  // --------------------------------------------------
  // Top <-> WeightMemory
  // --------------------------------------------------

  val activeWeightBase =
    weightBases(controller.io.layerIndex)

  weightMemory.io.readEnable :=
    top.io.weightReadEnable

  weightMemory.io.readAddress :=
    activeWeightBase +
    top.io.weightAddress

  top.io.weight :=
    weightMemory.io.readData

  // --------------------------------------------------
  // External status
  // --------------------------------------------------

  io.busy :=
    controller.io.busy

  io.done :=
    controller.io.done

  // Activation preload/readback still needs to
  // be exposed here.
}