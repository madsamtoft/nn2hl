# Shared convolution engine with two data banks

`TopConvMAC` uses one sequential `ConvMAC` engine for all layers in a layer
document. The engine requests individual input values and emits completed INT32
outputs. It contains the MAC and convolution counters; both data banks belong to
the top module.

```text
External image on io.in
          |
          v
       ConvMAC ---- optional ReLU + requantize ----> bank 0  (layer 0)
          ^                                           |
          +--------------- read bank 0 ---------------+
          |
          +-------- optional ReLU + requantize ----> bank 1  (layer 1)
          ^                                           |
          +--------------- read bank 1 ---------------+
          |
          +-------- optional ReLU + requantize ----> bank 0  (layer 2)
```

Layer 0 writes bank 0. Layer 1 reads bank 0 and writes bank 1. Subsequent layers
alternate the banks, overwriting a bank only after its earlier values have been
consumed. The final result is in bank `(numberOfLayers - 1) % 2`.
Both banks are sized for the largest layer output.

## Layer document

The example is in [config/conv_layers.json](../config/conv_layers.json).
Load it in Scala with:

```scala
val layers = model.ConvLayerInfo.load("config/conv_layers.json")
val top = Module(new TopConvMAC(layers))
```

This format describes a sequential chain of one or more convolution layers, with
optional ReLU and requantization after each convolution. It is separate from the
general graph format used by `ModelLoader` / `ModelTop`; Flatten, Linear,
branching, grouped convolution and dilation are not represented here.

The JSON root contains `"schemaVersion": 1` and a nonempty `layers` array:

| Layer field | Meaning |
| --- | --- |
| `name` | Human-readable layer name |
| `inChannels`, `outChannels` | Number of input and output feature maps |
| `pixelX`, `pixelY` | Input width and height |
| `kernelSize` | Square kernel width and height |
| `stride` | Window step in both dimensions; default 1 |
| `padding` | Number of zero rows/columns on each side; default 0 |
| `weights` | Flat signed INT8 weights; one kernel for each output/input channel pair |
| `bias` | One signed INT32 value per output channel |
| `requantizationScale` | Positive accumulator-to-output scale; default 1.0 |
| `relu` | Apply ReLU to the raw output before requantization; default false |

For each dimension:

```text
outputSize = floor((inputSize + 2 * padding - kernelSize) / stride) + 1
```

A following layer must have `inChannels` equal to the previous layer's
`outChannels`, with `pixelX` / `pixelY` equal to its output width/height.
The loader checks adjacency, dimensions, parameter counts, signed numeric ranges,
and that each scale can be represented by the Q30 multiplier. Unknown fields are
rejected so misspellings or unsupported quantization fields are not silently lost.

Weights use this order:

```text
weights[outputChannel][inputChannel][kernelY][kernelX]

flat address =
  ((outputChannel * inChannels + inputChannel) * kernelSize + kernelY)
  * kernelSize + kernelX
```

Activation bank addresses use channel-first row order:

```text
address = (channel * outputHeight + row) * outputWidth + column
```

The document is read when Chisel elaborates the design. Its shapes, weights,
biases and scales become constant tables selected by the runtime layer index.
The shared engine supports the maximum capacities required by the document.
Editing the document requires regenerating and synthesizing the hardware; the
FPGA does not read JSON files at runtime.

## Arithmetic between layers

The MAC uses signed INT8 operands and an INT32 accumulator. Bias is added once
per output; INT32 overflow wraps. The bias must already be quantized into the
accumulator scale (`inputScale * weightScale`).

Every bank holds signed INT8 activations sign-extended into INT32 words. The top
converts each raw convolution output before writing it:

```text
v = relu ? max(rawOutput, 0) : rawOutput
multiplier = round(requantizationScale * 2^30)
scaled = (v * multiplier + 2^29) >> 30       // signed arithmetic shift
bankValue = clamp(scaled, -128, 127)
```

Rounding chooses the nearest integer, with exact halves toward positive infinity
(for example `1.5 -> 2` and `-1.5 -> -1`). This convention must match the software
reference; it is not ties-to-even rounding. The scale represents
`inputScale * weightScale / outputScale`.

All activation and weight zero points must be zero (symmetric signed
quantization). This format does not support nonzero zero points. Raw INT32
convolution outputs cannot simply be reused as INT8 inputs, so requantization is
applied after every layer, including the final layer.

## Starting a run and reading the final bank

The first image is supplied as the signed INT8 `io.in(channel)(row)(column)`
tensor. The top serves its elements through a registered read response; there is
no initial image RAM in this version.

1. Set the input tensor, then pulse `start` while `busy` is false.
2. Hold the input stable until `done`. Starts while busy are ignored.
3. `currentLayer` identifies the active document entry; `writeBank` identifies
   its destination. `layerDone` pulses as each layer completes.
4. When `done` pulses, `outputReady` is asserted and `finalBank` identifies the
   completed bank.
5. Present an in-range `readAddress` and assert `readEnable`. After the next rising
   clock edge, `readValid` indicates that `readData` holds the selected final
   output. Results remain available until the next accepted start.

Reads are accepted only while idle with a complete result available, and not on
an edge that accepts a new start. Addresses outside the final output size do not
produce a read response.

For the example document, a single-channel 4x4 input containing 1 through 16
in row order gives:

```text
Input                 Layer 0 in bank 0      Layer 1 in bank 1
 1   2   3   4         4   5   6              7   8
 5   6   7   8         8   9  10             11  12
 9  10  11  12        12  13  14
13  14  15  16
```

The final linear readback order is `7, 8, 11, 12`.

Generate the default design with:

```text
sbt "runMain GenerateTopConvMAC"
```

A custom document and optional output directory can be passed to the generator:

```text
sbt "runMain GenerateTopConvMAC config/conv_layers.json target/generated/conv_mac"
```
