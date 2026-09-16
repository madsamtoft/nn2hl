import chisel3._
import operators.{Conv, Flatten, Linear}



class Top() extends Module {
  val io = IO(new Bundle {
    val memBlock0IO =  new flipped bundles.MemoryBlockIOBundle(dataW = 32, addrW = 3)
    val memBlock1IO =  new flipped bundles.MemoryBlockIOBundle(dataW = 32, addrW = 3)

    val start = Input(Bool())


    val addrcount = Input(UInt(32.W))
    val dataEnd = Input(Bool())
    val finish = input(Bool())

    val dataOut = Output(SInt(32.W))
    val dataValid = Output(Bool())

    val memSel = Output(Bool())  })
  val memHandler = Module(new memory.MemHandler(memSize = 8))
  val topMem = Module(new TopMemory())
  val topconv = Module(new TopConvMac())
  topMem.io.memBlock0IO <> io.memBlock0IO
  topMem.io.memBlock1IO <> io.memBlock1IO

  memHandler.io.start := io.start

  memHandler.io.addrcount := io.addrcount
  memHandler.io.dataEnd := io.dataEnd
  memHandler.io.finish := io.finish

  memHandler.io.dataOut := io.dataOut
  memHandler.io.dataValid := io.dataValid

  memHandler.io.memSel := io.memSel





}
