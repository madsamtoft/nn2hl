# Convolution connections

```text
External weight and bias -> Top -> TopConvMAC -> ConvMAC
                                     |
Activation reads/results <-> MemHandler <-> TopMemory
```

Top forwards `weight: SInt(8.W)` and `bias: SInt(32.W)` directly to TopConvMAC.
There is no weight RAM in Top. TopMemory and MemHandler handle activations and
results only. The InfoTable supplies dimensions and convolution configuration;
its JSON bias value is not used by this path. The direct bias input is captured
on an accepted `load` and shared by all output channels of that layer.
Changing bias after loading does not change the stored configuration.

## Sequential activation reads

On start, MemHandler captures `inputCount = inChannels * pixelY * pixelX`.
Its own counter reads addresses `0` through `inputCount - 1`, one per cycle,
then stops. The last response arrives one cycle after the final request.
MemHandler also owns the result write counter: it resets on start and increments
only when writeEnable is asserted. ConvMAC provides result data and validity,
not a result address. Top's resultAddress is an observation of MemHandler's
current write counter; it is meaningful as a result address when dataValid is high.
ConvMAC has no external activation-address output: it receives `activation`
and `activationValid`, storing each valid sample in CHW order.

This implementation buffers the full input tensor in a local SyncReadMem before
computing. Buffer capacity is set to the largest layer input by TopConvMAC.
Kernel indexing happens only inside ConvMAC, against that local buffer; neither
MemHandler nor TopMemory needs to know about convolution windows. This costs an
additional input-sized buffer and a preload phase; it is not a line-buffer
implementation that computes concurrently with the incoming stream.

## Weight timing

`weightAddress` selects a weight in OIHW order (output channel, input channel,
kernel row, kernel column). `weightReadEnable` in Top and
TopConvMAC, marks a new operand request. Supply the selected weight through the
following local-buffer response cycle. An asynchronous weight lookup or a
one-cycle synchronous weight source can satisfy this interface. Weight addresses
remain stable through that response cycle. There is no separate
weight-valid handshake: a source with independent/longer latency needs buffering
and response alignment before use. Padding taps issue no memory request.

## Driving Top

1. While idle, set `memoryAccess` true and preload CHW activations into one bank.
   Write each activation address before reading it; RAM is not reset.
2. Set `layerIndex` and the direct `bias` input, pulse `load` for one clock,
   then deassert it. Invalid indices and loads while busy are ignored.
3. Set `memoryAccess` false, choose `sourceBank` (false = bank 0, true = bank 1),
   and pulse `start`. Supply weights using the timing described above.
4. `dataValid`, `dataOut`, and `resultAddress` expose each result, which is
   written into the opposite bank on the next rising edge.
5. `finish` pulses after the last write. Enable external access for readback,
   or load the next layer configuration/bias and select the previous destination
   as its source bank. The caller sequences layers explicitly.

The sequential MAC uses signed INT8 operands and wrapping INT32 accumulation.
TopConvMAC applies the selected layer's Q30 requantization, saturation to INT8,
and optional ReLU. Results are sign-extended into 32-bit activation banks.
The activation banks are sized from the largest input/output tensor.
Source bank selection is latched on start, and external activation access is
blocked while busy. Reset cancels computation and clears loaded configuration,
but does not clear RAM. There is no output backpressure.

Run `sbt "testOnly operators.ConvMACTest TopConvMACTest TopTest MemHandlerTest"` for configuration,
operand timing, arithmetic, reset, bank reuse, and result readback checks.
FPGA resource usage and timing have not been measured.
