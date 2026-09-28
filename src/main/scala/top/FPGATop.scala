package top

import chisel3._

class FPGATop(modelName: String, parallelism: Int) extends RawModule {
  val FPGA_CLK = IO(Input(Clock()))
  val RESET = IO(Input(Bool()))
  val UART1_RX = IO(Input(Bool()))
  val UART1_TX = IO(Output(Bool()))

  // Construct modelReset from the board reset's polarity and synchronization.
  // Instantiate the UART and tensor-stream controllers in this clock domain.
  // Instantiate ModelTop using withClockAndReset(FPGA_CLK, modelReset).
  // Connect the controllers to model.io.in and model.io.out.
}
