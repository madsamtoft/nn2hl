module ParameterMemoryBank #(
  parameter integer DATA_WIDTH = 8,
  parameter integer DEPTH = 1,
  parameter integer ADDR_WIDTH = 1,
  parameter INIT_FILE = ""
) (
  input wire clock,
  input wire enable,
  input wire [ADDR_WIDTH-1:0] address,
  output reg [DATA_WIDTH-1:0] data
);
  // The Chisel owner bounds each bank's address width to avoid deep hard
  // cascades whose shared address pins can be split by register replication.
  (* ram_style = "block" *) reg [DATA_WIDTH-1:0] mem [0:DEPTH-1];

  initial begin
    $readmemh(INIT_FILE, mem);
  end

  always @(posedge clock) begin
    if (enable) begin
      data <= mem[address];
    end
  end
endmodule
