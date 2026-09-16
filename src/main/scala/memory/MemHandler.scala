import chisel3._
import operators.{Conv, Flatten, Linear}

object MemHandler(val memSize: Int) extends App {
    val io = IO(new Bundle {
        val memBlock0IO = flipped(new bundles.MemoryBlockIOBundle(dataW = 32, addrW = 3))
        val memBlock1IO = flipped(new bundles.MemoryBlockIOBundle(dataW = 32, addrW = 3))

        val start = Input(Bool())


        val addrcount = Input(UInt(32.W))
        val dataEnd = Input(Bool())
        val finish = input(Bool())

        val dataOut = Output(SInt(32.W))
        val dataValid = Output(Bool())

        val memSel = Output(Bool())
    })

    val memSel = RegInit(false.B)
    
    when(io.start) {
        memSel := false.B
        
        when(memSel) {
            io.memBlock0IO.readEnable := true.B
            io.memBlock0IO.readAddress := io.addrcount
            io.dataOut := io.memBlock0IO.readData
            io.dataValid := io.memBlock0IO.readValid
            io.memBlock1IO.readEnable := false.B
            io.memBlock1IO.readAddress := 0.U
        } .otherwise {
            io.memBlock1IO.readEnable := true.B
            io.memBlock1IO.readAddress := io.addrcount
            io.dataOut := io.memBlock1IO.readData
            io.dataValid := io.memBlock1IO.readValid
            io.memBlock0IO.readEnable := false.B
            io.memBlock0IO.readAddress := 0.U
        }

        when(io.dataEnd) {
            memSel := ~memSel
        }

    }

}

