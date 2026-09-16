# InfoTable loading example

The active example now does only this:

```text
config/conv_layers.json -> TopConvMAC.infoTable -> ConvMAC.info register
```

Set `layerIndex`, assert `load`, then advance one clock. `activeInfo` displays
the stored configuration. Changing the index with `load` low does not change it.
`loaded` stays true until reset. Invalid indices set `selectionValid` false and
cannot overwrite the stored configuration.

The default JSON has two layers: entry 0 has a 4x4 input and entry 1 has a 3x3
input. The table includes channels, dimensions, kernel, stride, and padding.
Weights are separate from the layer-info document. A scalar signed INT32 bias (default 0) is shared across all output channels and captured with the configuration.
No convolution, state machine, or memory-bank logic is active in this example.

The JSON is read at elaboration time. InfoTable is a combinational constant
lookup table, not a guarantee of block-RAM inference. ConvMAC captures it on
an enabled rising clock edge.

Run:

```text
sbt "testOnly operators.ConvMACTest TopConvMACTest"
sbt "runMain GenerateTopConvMAC"
```

VCD waveforms are written under `test_run_dir/`; generated hardware goes to
`target/generated/conv_mac/`.

Original active modules, tests, generator, and this document were preserved in
`backups/before-info-table-example/`. User-created copy files were preserved
beside their originals with `.scala.bak` extensions, avoiding duplicate classes.
Backups are exact snapshots and may require import updates when restored.
