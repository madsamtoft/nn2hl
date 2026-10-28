// Both ports share storage; no reset or replicated tensor. Cross-port writes
// to the same address and mixed read/write collisions are excluded by callers.
module RamTdpWf #(
  parameter DATA_WIDTH = 8,
  parameter ADDR_WIDTH = 10,
  parameter DEPTH = 1024
) (
  input clk,
  input a_en, a_wr,
  input [ADDR_WIDTH-1:0] a_addr,
  input [DATA_WIDTH-1:0] a_din,
  output reg [DATA_WIDTH-1:0] a_dout,
  input b_en, b_wr,
  input [ADDR_WIDTH-1:0] b_addr,
  input [DATA_WIDTH-1:0] b_din,
  output reg [DATA_WIDTH-1:0] b_dout
);
  (* ram_style = "block" *) reg [DATA_WIDTH-1:0] ram [0:DEPTH-1];
  always @(posedge clk) begin
    if (a_en) begin
      if (a_wr) begin
        ram[a_addr] <= a_din;
        a_dout <= a_din;
      end else a_dout <= ram[a_addr];
    end
  end
  always @(posedge clk) begin
    if (b_en) begin
      if (b_wr) begin
        ram[b_addr] <= b_din;
        b_dout <= b_din;
      end else b_dout <= ram[b_addr];
    end
  end
endmodule
