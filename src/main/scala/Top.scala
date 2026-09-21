import chisel3._
import chisel3.util._

import bundles.{ConvLayerConfigBundle, MemoryBlockIOBundle}
import model.ConvLayerInfo

/** Convolution top-level with two activation banks.
  *
  * Bank selection:
  *   sourceBank = false: read bank 0, write bank 1.
  *   sourceBank = true:  read bank 1, write bank 0.
  *
  * Configuration:
  *   - Pulse load while idle to capture layerIndex and bias.
  *   - Pulse start on a later cycle with memoryAccess low.
  *   - sourceBank is captured when start is accepted.
  *
  * Memory requirements:
  *   - TopMemory provides one-cycle synchronous reads.
  *   - External weight memory provides one-cycle synchronous reads.
  *   - Both memories accept one request per clock.
  *   - Neither memory inserts stalls.
  *
  * TopConvMAC generates activation and weight addresses itself.
  * No sequential MemHandler or separate window generator is required.
  *
  * Activation banks store 32-bit words. The low eight bits of each
  * source word are interpreted as a signed INT8 activation.
  * Results are requantized INT8 values sign-extended to 32 bits.
  *
  * While idle, memoryAccess grants external preload/readback access.
  * Results are written to consecutive destination addresses from zero.
  * finish pulses after the final result has been written.
  */
class Top(
  val layers: Seq[ConvLayerInfo] =
    ConvLayerInfo.load("config/conv_layers.json")
) extends Module {

  ConvLayerInfo.validateProgram(layers)

  private val memSize = math.max(
    8,
    layers.map { layer =>
      math.max(layer.inputElements, layer.outputElements)
    }.max
  )

  private val addrW =
    math.max(1, log2Ceil(memSize))

  private val layerIndexW =
    math.max(1, log2Ceil(layers.size))

  require(addrW <= 32, "Activation addresses must fit in 32 bits")

  val io = IO(new Bundle {
    // External activation-bank access, available while idle.
    val memBlock0IO = new MemoryBlockIOBundle(32, addrW)
    val memBlock1IO = new MemoryBlockIOBundle(32, addrW)

    // External parameter memory.
    val weight = Input(SInt(8.W))
    val bias = Input(SInt(32.W))
    val weightAddress = Output(UInt(32.W))
    val weightReadEnable = Output(Bool())

    // Activation-bank access and selection.
    val memoryAccess = Input(Bool())
    val sourceBank = Input(Bool())

    // Execution control.
    val start = Input(Bool())
    val busy = Output(Bool())
    val finish = Output(Bool())

    // Result observation.
    // dataOut and resultAddress are valid when dataValid is high.
    val dataOut = Output(SInt(32.W))
    val dataValid = Output(Bool())
    val resultAddress = Output(UInt(32.W))

    // Source bank captured for the current/most recent execution.
    val memSel = Output(Bool())

    // Layer configuration.
    val layerIndex = Input(UInt(layerIndexW.W))
    val load = Input(Bool())
    val selectionValid = Output(Bool())
    val inputCount = Output(UInt(32.W))
    val activeInfo = Output(new ConvLayerConfigBundle)
    val loaded = Output(Bool())
  })

  val topMem = Module(new TopMemory(memSize))
  val topconv = Module(new TopConvMAC(layers))

  // ------------------------------------------------------------
  // Configuration and execution control
  // ------------------------------------------------------------

  topconv.io.layerIndex := io.layerIndex
  topconv.io.load := io.load
  topconv.io.bias := io.bias

  val startAccepted =
    io.start &&
    !io.memoryAccess &&
    !topconv.io.busy &&
    topconv.io.loaded &&
    !io.load &&
    !reset.asBool

  topconv.io.start := startAccepted

  io.selectionValid := topconv.io.selectionValid
  io.inputCount := topconv.io.inputCount
  io.activeInfo := topconv.io.activeInfo
  io.loaded := topconv.io.loaded

  io.busy := topconv.io.busy
  io.finish := topconv.io.finish

  // ------------------------------------------------------------
  // Source-bank selection
  // ------------------------------------------------------------

  val sourceBank = RegInit(true.B)

  when(startAccepted) {
    sourceBank := io.sourceBank
  }

  // TopConvMAC issues its first read on the start-acceptance edge.
  // Before that edge, the register still contains the old bank.
  val requestSourceBank =
    Mux(startAccepted, io.sourceBank, sourceBank)

  io.memSel := sourceBank

  // ------------------------------------------------------------
  // Sequential destination write address
  // ------------------------------------------------------------

  val outputAddress = RegInit(0.U(32.W))

  when(startAccepted) {
    outputAddress := 0.U
  }.elsewhen(topconv.io.resultValid) {
    outputAddress := outputAddress + 1.U
  }

  val resultWriteEnable =
    topconv.io.resultValid && !reset.asBool

  io.dataOut := topconv.io.result
  io.dataValid := resultWriteEnable
  io.resultAddress := outputAddress

  // ------------------------------------------------------------
  // Activation-bank routing
  // ------------------------------------------------------------

  val externalAccess =
    io.memoryAccess &&
    !topconv.io.busy &&
    !reset.asBool

  for ((bank, external, bankIndex) <- Seq(
    (topMem.io.memBlock0IO, io.memBlock0IO, 0),
    (topMem.io.memBlock1IO, io.memBlock1IO, 1)
  )) {
    // Read from the selected source bank.
    val isSource =
      requestSourceBank === (bankIndex == 1).B

    // Write into the opposite bank.
    val isDestination =
      sourceBank =/= (bankIndex == 1).B

    bank.readEnable := Mux(
      externalAccess,
      external.readEnable,
      topconv.io.activationReadEnable && isSource
    )

    bank.readAddress := Mux(
      externalAccess,
      external.readAddress,
      topconv.io.activationAddress(addrW - 1, 0)
    )

    bank.writeEnable := Mux(
      externalAccess,
      external.writeEnable,
      resultWriteEnable && isDestination
    )

    bank.writeAddress := Mux(
      externalAccess,
      external.writeAddress,
      outputAddress(addrW - 1, 0)
    )

    bank.writeData := Mux(
      externalAccess,
      external.writeData,
      topconv.io.result
    )

    // Align external response ownership with the synchronous read.
    val externalResponse = RegNext(
      externalAccess && external.readEnable,
      false.B
    )

    external.readData := bank.readData
    external.readValid :=
      bank.readValid && externalResponse && !reset.asBool
  }

  // The captured bank selection is aligned with the response to
  // the first read and remains fixed throughout the computation.
  val activationResponse = Mux(
    sourceBank,
    topMem.io.memBlock1IO.readData,
    topMem.io.memBlock0IO.readData
  )

  topconv.io.activation :=
    activationResponse(7, 0).asSInt

  // ------------------------------------------------------------
  // External weight-memory interface
  // ------------------------------------------------------------

  topconv.io.weight := io.weight

  io.weightAddress := topconv.io.weightAddress
  io.weightReadEnable := topconv.io.weightReadEnable
}