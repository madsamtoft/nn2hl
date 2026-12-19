# SMS and housing demonstrations

Run these commands from the repository root. Each nonblank line in an input
file produces one single-sample tensor. Use `INPUT_TXT=path/to/input.txt` to
override the defaults. Paths are relative to the repository root.

## Prepare and inspect the integer reference offline

```sh
make -C demonstration prepare MODEL=sms_cnn
make -C demonstration prepare MODEL=housing_mlp
```

- [SMS examples](sms/input.txt) accept one UTF-8 message per line. Optionally
  prefix a message with `ham` or `spam` and a literal tab. The label is for
  comparison only. The training encoder takes the first 160 characters,
  replaces non-ASCII characters with `?`, and zero-pads unused positions.
  The 128 ASCII channels produce 20,480 signed INT8 bytes per message.
- [Housing examples](housing/input.txt) use zero-based California Housing
  dataset indices near the 10th, 50th and 90th percentiles of target value.
  Alternatively, supply eight raw numbers per line separated by commas or spaces
  in this order — MedInc, HouseAge, AveRooms, AveBedrms, Population, AveOccup,
  Latitude, Longitude. For example, `8.3252,41,6.9841,1.0238,322,2.5556,37.88,-122.23`.
  Custom rows have no dataset target. Both formats use the full training dataset
  to fit the same StandardScaler as training. Set `DATA_DIR` if the scikit-learn
  dataset cache is outside `data/`. The demo never downloads or trains a model.

## Run on the board

Use the corresponding quantized bitstream for each command. The first command
in each pair programs SRAM from an existing P=1 build. Skip it if the correct
model is already loaded. These examples assume a 1 Mbaud image.
Match the port and baud to your adapter and build.

```sh
make fpga-program-only MODEL=sms_cnn
make -C demonstration infer MODEL=sms_cnn UART_PORT=/dev/ttyUSB0 UART_BAUD=1000000

make fpga-program-only MODEL=housing_mlp
make -C demonstration infer MODEL=housing_mlp UART_PORT=/dev/ttyUSB0 UART_BAUD=1000000
```

For these models, `demo` is an alias for `infer`. Inference prepares inputs again
and processes the batch one UART transaction at a time. The default directories
are `build/demonstration/<model>_int8/reference` and
`build/demonstration/<model>_int8/uart`. Repeat runs automatically use a fresh
directory such as `uart-002` or `reference-002`, even after an interrupted run.
An explicit `OUT_DIR` must be new. Each numbered sample folder holds input and expected HEX, plus output HEX when
using UART. The integer reference uses the standard 32 fractional bits for
requantization. Manual examples are separate from trusted verification vectors.

Use `results.csv` for the report. SMS scores are signed INT8 logits ordered
ham then spam. The larger score wins, with ham first on a tie. Housing estimates
use the output scale and zero point, multiplied by $100,000 per dataset unit.
The full-dataset examples demonstrate execution and do not measure held-out accuracy.

Only UART runs include FPGA columns. The `exact_match` column compares the
entire FPGA tensor with the software integer reference. A disagreement returns
a failing exit status after saving all completed rows. An incorrect class or
a price estimate far from the dataset target can still be an exact hardware match.
