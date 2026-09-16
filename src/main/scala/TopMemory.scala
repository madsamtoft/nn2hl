import chisel3._
import operators.{Conv, Flatten, Linear}



class TopMemory() extends Module {
  val io = IO(new Bundle {
    val memBlock0IO =  new bundles.MemoryBlockIOBundle(dataW = 32, addrW = 3)
    val memBlock1IO =  new bundles.MemoryBlockIOBundle(dataW = 32, addrW = 3)
  })


  // Connect the memory block I/O to the top-level I/O
  val memBlock0 = Module(new memory.MEMBlock(dataW = 32, N = 8))
  memBlock0.io.writeEnable  := io.memBlock0IO.writeEnable
  memBlock0.io.writeAddress := io.memBlock0IO.writeAddress
  memBlock0.io.writeData    := io.memBlock0IO.writeData
  memBlock0.io.readEnable   := io.memBlock0IO.readEnable
  memBlock0.io.readAddress  := io.memBlock0IO.readAddress
  io.memBlock0IO.readData     := memBlock0.io.readData
  io.memBlock0IO.readValid    := memBlock0.io.readValid
  

  val memBlock1 = Module(new memory.MEMBlock(dataW = 32, N = 8))
  memBlock1.io.writeEnable  := io.memBlock1IO.writeEnable
  memBlock1.io.writeAddress := io.memBlock1IO.writeAddress  
  memBlock1.io.writeData    := io.memBlock1IO.writeData
  memBlock1.io.readEnable   := io.memBlock1IO.readEnable
  memBlock1.io.readAddress  := io.memBlock1IO.readAddress
  io.memBlock1IO.readData     := memBlock1.io.readData
  io.memBlock1IO.readValid    := memBlock1.io.readValid



}
