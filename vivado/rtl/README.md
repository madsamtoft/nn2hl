Place your board-level Verilog, SystemVerilog or VHDL wrapper here.

The wrapper instantiates the generated `ModelTop` module and connects its
ready/valid tensor streams to your chosen board interface. Handle the board
clock, reset polarity/synchronization, and any clock-domain crossings here.
Match the wrapper's lane count to the selected `PARALLELISM`.

Set `FPGA_TOP` to the wrapper's module/entity name for `fpga-build`,
`fpga-program` and `fpga-program-only`.

The workflow can synthesize `ModelTop` directly for resource estimates before
the board wrapper exists. No placeholder wrapper that ties off model I/O is
provided, because it would allow synthesis to remove useful network logic.
