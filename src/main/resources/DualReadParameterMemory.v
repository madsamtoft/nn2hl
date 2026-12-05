module DualReadParameterMemoryBank #(
  parameter integer DATA_WIDTH = 8,
  parameter integer DEPTH = 1,
  parameter integer ADDR_WIDTH = 1,
  parameter INIT_FILE = ""
) (
  input wire clock,
  input wire enableA,
  input wire [ADDR_WIDTH-1:0] addressA,
  output reg [DATA_WIDTH-1:0] dataA,
  input wire enableB,
  input wire [ADDR_WIDTH-1:0] addressB,
  output reg [DATA_WIDTH-1:0] dataB
);
  (* ram_style = "block" *) reg [DATA_WIDTH-1:0] mem [0:DEPTH-1];

  initial begin
    $readmemh(INIT_FILE, mem);
  end

  always @(posedge clock) begin
    if (enableA) begin
      dataA <= mem[addressA];
    end
    if (enableB) begin
      dataB <= mem[addressB];
    end
  end
endmodule
