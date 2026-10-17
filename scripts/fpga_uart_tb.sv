// P=1 diagnostic bench for the exported RTL, including the actual RX/TX FSMs.
`timescale 1ns/1ps
module fpga_uart_tb;
  reg clock = 0;
  always #5 clock = ~clock;
  reg reset = 0;
  reg rx = 1;
  wire tx;
  FPGATop dut(.FPGA_CLK(clock), .RESET(reset), .UART1_RX(rx), .UART1_TX(tx));
  reg [7:0] inputs [0:1048575];
  reg [7:0] expected [0:1048575];
  integer input_size, output_size, cpb, repetitions, gap, max_cycles;
  integer prefix_elements, prefix_pause;
  integer loaded = 0, produced = 0, received = 0, capture;
  integer errors = 0;
  integer cycle = 0;
  event report_results;
  string input_file, expected_file, capture_file;
  `include "parameter_probes.svh"

  // Observe acceptance rather than inferring it from UART transmission.
  always @(posedge clock) begin
    cycle <= cycle + 1;
    if (!dut.network_reset && cycle > 8) begin
      if (dut.bridge.fault) $fatal(1, "Bridge fault at cycle %0d", cycle);
      if (dut.network_io_in_valid && dut.network_io_in_ready) begin
        if (dut.network_io_in_bits_data_0 !== inputs[loaded % input_size] ||
            !dut.network_io_in_bits_laneValid_0 ||
            dut.network_io_in_bits_last !== (loaded % input_size == input_size - 1))
          $fatal(1, "First input divergence at accepted element %0d", loaded);
        loaded = loaded + 1;
      end
      if (dut.network_io_out_valid && dut.network_io_out_ready) begin
        $display("MODEL[%0d] cycle=%0d hex=%02x signed=%0d", produced, cycle,
                 dut.network_io_out_bits_data_0, $signed(dut.network_io_out_bits_data_0));
        if (dut.network_io_out_bits_data_0 !== expected[produced % output_size]) errors = errors + 1;
        if (!dut.network_io_out_bits_laneValid_0 ||
            dut.network_io_out_bits_last !== (produced % output_size == output_size - 1))
          $fatal(1, "Invalid output metadata at %0d", produced);
        produced = produced + 1;
      end
    end
  end

  // Independent serial decoder: sample bit centres, check the stop bit.
  initial begin : decode
    reg [7:0] value;
    wait(cycle > 8);
    forever begin
      @(negedge tx);
      if (loaded < (received / output_size + 1) * input_size)
        $fatal(1, "TX started before the full input tensor was accepted");
      repeat(cpb / 2) @(negedge clock);
      if (tx !== 0) $fatal(1, "False start");
      for (integer bit_index = 0; bit_index < 8; bit_index = bit_index + 1) begin
        repeat(cpb) @(negedge clock);
        value[bit_index] = tx;
      end
      repeat(cpb) @(negedge clock);
      if (tx !== 1) $fatal(1, "Invalid TX stop bit");
      $display("UART[%0d] cycle=%0d hex=%02x signed=%0d expected=%02x", received,
               cycle, value, $signed(value), expected[received % output_size]);
      $fdisplay(capture, "%02x", value);
      if (value !== expected[received % output_size]) errors = errors + 1;
      repeat(cpb - cpb / 2) @(negedge clock);
      received = received + 1;
    end
  end

  task send_byte(input reg [7:0] value);
    rx = 0;
    repeat(cpb) @(negedge clock);
    for (integer bit_index = 0; bit_index < 8; bit_index = bit_index + 1) begin
      rx = value[bit_index];
      repeat(cpb) @(negedge clock);
    end
    rx = 1;
    repeat(cpb + gap) @(negedge clock);
  endtask

  initial begin
    if (!$value$plusargs("INPUT=%s", input_file) || !$value$plusargs("EXPECTED=%s", expected_file) ||
        !$value$plusargs("CAPTURE=%s", capture_file) || !$value$plusargs("INPUTS=%d", input_size) ||
        !$value$plusargs("OUTPUTS=%d", output_size) || !$value$plusargs("CPB=%d", cpb) ||
        !$value$plusargs("REPEAT=%d", repetitions) || !$value$plusargs("GAP=%d", gap) ||
        !$value$plusargs("PREFIX=%d", prefix_elements) || !$value$plusargs("PAUSE=%d", prefix_pause) ||
        !$value$plusargs("MAX_CYCLES=%d", max_cycles)) $fatal(1, "Missing bench arguments");
    if (input_size > 1048576 || output_size > 1048576 || cpb < 8) $fatal(1, "Invalid bench dimensions/timing");
    $readmemh(input_file, inputs, 0, input_size - 1);
    $readmemh(expected_file, expected, 0, output_size - 1);
    capture = $fopen(capture_file, "w");
    if (capture == 0) $fatal(1, "Cannot open capture");
    @(negedge clock); reset = 1;
    repeat(8) @(negedge clock);
    reset = 0;
    repeat(8) @(negedge clock);
    for (integer transaction = 0; transaction < repetitions; transaction = transaction + 1) begin
      for (integer element = 0; element < input_size; element = element + 1) begin
        send_byte(inputs[element]);
        if (element + 1 == prefix_elements) repeat(prefix_pause) @(negedge clock);
      end
      wait(received == (transaction + 1) * output_size);
      // Allow the completed stop-bit notification to rearm the bridge.
      repeat(8) @(negedge clock);
      $display("TRANSACTION %0d loaded=%0d produced=%0d received=%0d", transaction, loaded, produced, received);
    end
    if (loaded != repetitions * input_size || produced != repetitions * output_size)
      $fatal(1, "Wrong accepted transfer counts");
    repeat(cpb * 12) @(negedge clock);
    if (received != repetitions * output_size) $fatal(1, "Unexpected trailing output");
    $fclose(capture);
    -> report_results;
    #1;
    if (errors != 0) $fatal(1, "%0d model/serial/stream mismatches", errors);
    $display("PASS: serial bytes, accepted inputs/outputs, final markers, repeated transactions");
    $finish;
  end
  initial begin
    wait(max_cycles > 0);
    repeat(max_cycles) @(posedge clock);
    $fatal(1, "Watchdog: loaded=%0d produced=%0d received=%0d", loaded, produced, received);
  end
endmodule
