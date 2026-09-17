package helpers

// Advance to the next input/kernel tap.
  //Called only after an activation/weight pair has been consumed.
  def advanceTap(): Unit = {
    when(kx === infoReg.kernelSize - 1.U) {
      kx := 0.U
      when(ky === infoReg.kernelSize - 1.U) {
        ky := 0.U
        when(ic === infoReg.inChannels - 1.U) {
          ic := 0.U
          // All taps for the current output are complete.
          state := sEmit
        }.otherwise {
          ic := ic + 1.U
        }
      }.otherwise {
        ky := ky + 1.U
      }
    }.otherwise {
      kx := kx + 1.U
    }
  }

  //Advance to the next output coordinate.
  // Called after the current result has been emitted.
  def advanceOutput(): Unit = {
    when(ox === infoReg.outputWidth - 1.U) {
      ox := 0.U
      when(oy === infoReg.outputHeight - 1.U) {
        oy := 0.U
        when(oc === infoReg.outChannels - 1.U) {
          oc := 0.U
          state := sIdle
          finishReg := true.B
        }.otherwise {
          oc := oc + 1.U
          accumulator := infoReg.bias
          state := sCompute
        }
      }.otherwise {
        oy := oy + 1.U
        accumulator := infoReg.bias
        state := sCompute
      }
    }.otherwise {
      ox := ox + 1.U
      accumulator := infoReg.bias
      state := sCompute
    }
  }
