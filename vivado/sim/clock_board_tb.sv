// Vendor simulation only: never added to sources_1 or Chisel resources.
`timescale 1ns/1ps
module clock_board_tb;
    parameter real INPUT_MHZ = 50.0;
    parameter real OUTPUT_MHZ = 100.0;
    localparam real PERIOD = 1000.0 / OUTPUT_MHZ;
    reg clk = 0;
    // Power-up must be held in reset by !locked without pressing the button.
    reg reset_n = 1;
    wire tx;
    ShengtengMiniTop dut(.FPGA_CLK(clk), .RESET(reset_n), .UART1_RX(1'b1), .UART1_TX(tx));
    always #(500.0 / INPUT_MHZ) clk = ~clk;

    task automatic check_reset;
        if (dut.design_.modelReset !== 1'b1) $fatal(1, "Internal reset was not asserted");
    endtask

    task automatic check_release;
        // Called between rising edges, after lock. Exactly the existing two flops.
        check_reset();
        @(posedge dut.clockGenerator.clk_out); #0.001;
        check_reset();
        @(posedge dut.clockGenerator.clk_out); #0.001;
        if (dut.design_.modelReset !== 1'b0) $fatal(1, "Reset did not release after two generated-clock edges");
        @(posedge dut.clockGenerator.clk_out); #0.001;
        if (tx !== 1'b1) $fatal(1, "UART must idle high after reset");
    endtask

    real previous_edge;
    real measured;
    integer marker;
    initial begin
        // No button reset at configuration: lock gates the existing release chain.
        #200;
        check_reset();
        if (dut.clockGenerator.locked !== 1'b0) $fatal(1, "PLL locked before startup check");
        wait (dut.clockGenerator.locked === 1'b1);
        #0.001;
        check_release();
        @(posedge dut.clockGenerator.clk_out);
        previous_edge = $realtime;
        repeat (100) begin
            @(posedge dut.clockGenerator.clk_out);
            measured = $realtime - previous_edge;
            if (measured < PERIOD - 0.01 || measured > PERIOD + 0.01)
                $fatal(1, "Wrong clock period: %f ns, expected %f", measured, PERIOD);
            previous_edge = $realtime;
        end

        // Inject lock loss while the clock is running to exercise board reset
        // independently of the vendor model's input-clock-stop detection.
        @(negedge dut.clockGenerator.clk_out);
        force dut.clockGenerator.locked = 1'b0;
        #0.001; check_reset();
        repeat (4) @(negedge dut.clockGenerator.clk_out);
        check_reset();
        release dut.clockGenerator.locked;
        #0.001; check_release();

        // Physical button assertion is asynchronous; the PLL must relock.
        @(negedge dut.clockGenerator.clk_out);
        #1; reset_n = 0;
        #0.001; check_reset();
        #200;
        if (dut.clockGenerator.locked !== 1'b0) $fatal(1, "PLL failed to unlock on reset");
        reset_n = 1;
        wait (dut.clockGenerator.locked === 1'b1);
        #0.001; check_release();
        marker = $fopen("clock_sim.pass", "w");
        $fdisplay(marker, "PASS: vendor PLL lock/relock, output period, asynchronous reset, two-edge release, injected lock loss, UART idle");
        $fclose(marker);
        $display("CLOCK BOARD SIMULATION PASS");
        $finish;
    end
    initial begin
        #500000;
        $fatal(1, "Clock/reset simulation timed out");
    end
endmodule
