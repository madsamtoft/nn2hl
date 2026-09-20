import chisel3._
import chisel3.util._
import bundles.{ConvLayerConfigBundle, MemoryBlockIOBundle}
import model.ConvLayerInfo

/** Integration scaffold: a window generator with flow control is still required between
  * the sequential MemHandler stream and TopConvMAC before general convolution can run.
  * While idle, memoryAccess grants external activation preload/readback.
  * Weights are requested through weightAddress/weightReadEnable and bias is
  * sampled on load; both are supplied by the external parameter memory.
  * Pulse load, then start on a later cycle. finish pulses after the last write.
  * Results are requantized INT8 values sign-extended in 32-bit activation banks.
  */
class Top(val layers: Seq[ConvLayerInfo] = ConvLayerInfo.load("config/conv_layers.json")) extends Module {
  ConvLayerInfo.validateProgram(layers)
  val memSize = math.max(8, layers.map(l => math.max(l.inputElements, l.outputElements)).max)
  private val addrW = math.max(1, log2Ceil(memSize))
  val io = IO(new Bundle {
    val memBlock0IO = new MemoryBlockIOBundle(32, addrW)
    val memBlock1IO = new MemoryBlockIOBundle(32, addrW)
    val weight = Input(SInt(8.W))
    val bias = Input(SInt(32.W))
    val weightAddress = Output(UInt(32.W))
    val weightReadEnable = Output(Bool())
    val memoryAccess = Input(Bool())
    val sourceBank = Input(Bool())
    val start = Input(Bool())
    val busy = Output(Bool())
    val finish = Output(Bool())
    val dataOut = Output(SInt(32.W))
    val dataValid = Output(Bool())
    val resultAddress = Output(UInt(32.W))
    val memSel = Output(Bool())
    val layerIndex = Input(UInt(math.max(1, log2Ceil(layers.size)).W))
    val load = Input(Bool())
    val selectionValid = Output(Bool())
    val inputCount = Output(UInt(32.W))
    val activeInfo = Output(new ConvLayerConfigBundle)
    val loaded = Output(Bool())
  })
  val memHandler = Module(new memory.MemHandler(memSize))
  val topMem = Module(new TopMemory(memSize))
  val topconv = Module(new TopConvMAC(layers))
  val externalAccess = io.memoryAccess && !topconv.io.busy
  val startAccepted = io.start && !io.memoryAccess && !topconv.io.busy && topconv.io.loaded && !io.load
  val sourceBank = RegInit(true.B)
  when(startAccepted) { sourceBank := io.sourceBank }
  topconv.io.layerIndex := io.layerIndex
  topconv.io.load := io.load
  topconv.io.start := startAccepted
  io.selectionValid := topconv.io.selectionValid
  io.inputCount := topconv.io.inputCount
  io.activeInfo := topconv.io.activeInfo
  io.loaded := topconv.io.loaded
  io.busy := topconv.io.busy
  io.finish := topconv.io.finish
  io.memSel := sourceBank

  for ((bank, handler, external) <- Seq(
    (topMem.io.memBlock0IO, memHandler.io.memBlock0IO, io.memBlock0IO),
    (topMem.io.memBlock1IO, memHandler.io.memBlock1IO, io.memBlock1IO))) {
    bank.writeEnable := Mux(externalAccess, external.writeEnable, handler.writeEnable)
    bank.writeAddress := Mux(externalAccess, external.writeAddress, handler.writeAddress)
    bank.writeData := Mux(externalAccess, external.writeData, handler.writeData)
    bank.readEnable := Mux(externalAccess, external.readEnable, handler.readEnable)
    bank.readAddress := Mux(externalAccess, external.readAddress, handler.readAddress)
    val externalResponse = RegNext(externalAccess, false.B)
    external.readData := bank.readData
    external.readValid := bank.readValid && externalResponse
    handler.readData := bank.readData
    handler.readValid := bank.readValid && !externalResponse
  }
  memHandler.io.sourceBank := sourceBank
  memHandler.io.start := startAccepted
  memHandler.io.inputCount := topconv.io.inputCount
  memHandler.io.writeEnable := topconv.io.resultValid
  memHandler.io.writeData := topconv.io.result
  topconv.io.activationValid := memHandler.io.dataValid
  topconv.io.activation := memHandler.io.dataOut(7, 0).asSInt
  topconv.io.weight := io.weight
  topconv.io.bias := io.bias
  io.weightAddress := topconv.io.weightAddress
  io.weightReadEnable := topconv.io.weightReadEnable
  io.dataOut := topconv.io.result
  io.dataValid := topconv.io.resultValid
  io.resultAddress := memHandler.io.writeAddress
}
