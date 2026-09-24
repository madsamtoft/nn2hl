import chisel3._
import chisel3.util._
import bundles._

class NetworkController(
  layerCount: Int
) extends Module {

  require(layerCount > 0)

  private val layerIndexWidth =
    math.max(1, log2Ceil(layerCount))

  val io = IO(new Bundle {

    // External inference control
    val startInference = Input(Bool())

    val busy = Output(Bool())
    val done = Output(Bool())

    // Status coming from Top
    val topBusy = Input(Bool())
    val topFinish = Input(Bool())
    val topLoaded = Input(Bool())

    // Control going to Top
    val layerIndex =
      Output(UInt(layerIndexWidth.W))

    val load =
      Output(Bool())

    val start =
      Output(Bool())

    val sourceBank =
      Output(Bool())
  })

  val sIdle ::      sLoad ::      sStart ::      sWait ::      sDone ::      Nil =    Enum(5)

  val state =
    RegInit(sIdle)

  val currentLayer =
    RegInit(0.U(layerIndexWidth.W))

  // Defaults
  io.layerIndex := currentLayer

  io.load := false.B
  io.start := false.B

  io.busy :=
    state =/= sIdle &&
    state =/= sDone

  io.done :=
    state === sDone

  /*
   * Ping-pong banks:
   *
   * layer 0: bank 0 -> bank 1
   * layer 1: bank 1 -> bank 0
   * layer 2: bank 0 -> bank 1
   */
  io.sourceBank :=
    currentLayer(0)

  switch(state) {

    is(sIdle) {

      when(io.startInference) {

        currentLayer := 0.U

        state := sLoad
      }
    }

    is(sLoad) {

      /*
       * Top captures layerIndex + bias
       * while load is asserted.
       */
      io.load := true.B

      state := sStart
    }

    is(sStart) {

      /*
       * load is now low.
       *
       * Pulse Top.start.
       */
      io.start := true.B

      state := sWait
    }

    is(sWait) {

      when(io.topFinish) {

        when(currentLayer === (layerCount - 1).U) {

          state := sDone

        }.otherwise {

          currentLayer :=
            currentLayer + 1.U

          state := sLoad
        }
      }
    }

    is(sDone) {

      /*
       * Wait for external start to return low
       * before allowing another inference.
       */
      when(!io.startInference) {
        state := sIdle
      }
    }
  }
}