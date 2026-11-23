# MNIST P=8 routed timing comparison

Read-only inspection on 2026-10-22. Existing builds and source files were not modified.

## Finding

The routed worst setup paths are different. The non-dual build is limited by an
activation-fabric request-address-to-RAM-address path (+0.357 ns). The dual build
is limited by executor state through stage reset and convolution parameter
arbitration to `stage_2/convDelivery/channel_4_reg[3]/CE` (+0.111 ns).

Comparing the same state-to-channel-enable endpoints in the two routed checkpoints:

| Metric | Non-dual | Dual | Dual minus non-dual |
| --- | ---: | ---: | ---: |
| Setup slack | +1.200 ns | +0.111 ns | -1.089 ns |
| Data-path delay | 8.492 ns | 9.465 ns | +0.973 ns |
| Cell delay | 1.324 ns | 1.937 ns | +0.613 ns |
| Net delay | 7.168 ns | 7.528 ns | +0.360 ns |
| Clock skew including CPR | -0.045 ns | -0.161 ns | -0.116 ns |
| LUT levels on slowest path | 9 | 9 | 0 |

The same endpoints can select different internal arbitration branches. Non-dual
traverses arbiter_5/arbiter_6; dual traverses arbiter_3. Physical LUT pin/packing
choices affect cell delay as well as net delay; equal depth does not imply equal
cell delay. The LUT composition of the selected routed paths differs.

## Mapping evidence

Both saved synthesis input cones contain 641 cells, including 369 LUTs. A recursive
structural comparison preserves LUT boundaries, functions and sequential-source
identities, while normalizing LUT input permutations and internal cell names.
The endpoint enable-cone hashes match, and the sets of all 369 LUT structural
signatures match. Thus there is no additional synthesized logic in this cone;
the regression is in physical implementation. This is a structural comparison,
not formal equivalence or functional simulation.

See `retry/cone_comparison.json`, `retry/*_synth_cone.txt`, and `compare_cones.py`.
Registered/RAM outputs are structural leaves; register next-state and memory
contents are outside this combinational-cone comparison.

The generated RTL has 207 byte-identical common modules. The only differing
common module is BankedActivationMemory; ActivationBank is replaced by DualPortRAM.
Both ConvParameterDelivery modules are byte-identical across builds.
Model and parameter hashes, precision (32/24), P=8, top, part, 100 MHz core clock,
Vivado 2026.1 build 6511674, synthesis command and implementation commands match.
Project files specify default synthesis/implementation strategies, six threads
and disabled automatic incremental checkpoints in both. The recorded generated
RTL hashes match the files inspected. No saved clean-Git/source-diff identity was
established for the historical builds. Current source is used to explain the
matching generated logic; no historical software-test result is claimed.

## Code dependency and physical sensitivity

BankedModelExecutor.scala lines 101-108 decode executor state and stage index
into stage active/local reset. ConvParameterBanks.scala line 72 gates parameter
requests with that reset; requests feed the RR grant/broadcast network, and lines
80-85 update channel on grant and endGroup.

The synthesized stage-reset driver directly drives the channel register R input,
and also gates parameter requests. It has 579 loads in BOTH builds. On the
selected routed paths its net delay is 1.342 ns non-dual and 1.522 ns dual.
It explains an important sensitivity, not the entire 1.089 ns regression.
The dual path is 79.536% routing delay. Exact implementation placement and LUT
arcs are in the routed detailed reports and `retry/p8-dual_route_structure.txt`.

The focused optimization target is stage-local reset/control distribution and
the combinational parameter grant/broadcast path. A fix must preserve reset,
acceptance and counter-update semantics and be validated separately. No source,
constraint, implementation directive, bitstream or board-state change was made.

## Evidence and execution

- `p8_route_same_path.rpt`: fresh non-dual report from its saved routed checkpoint.
- `retry/p8-dual_route_same_path.rpt`: fresh dual report from its saved routed checkpoint.
- `*_worst.rpt` and `*_endpoint.rpt`: additional paths in the same designs.
- `checkpoint-identities.json`: hashes of inspected synthesis/routed checkpoints and RTL identity files.
- `retry/vivado.log`: corrected inspection completed with exit status zero.

The initial inspection stopped after writing the non-dual reports because the
script queried an unavailable timing-path property. Its log is retained in
`vivado.log`; the corrected script uses the detailed report and finishes in
`retry/`. The initial deprecated `report_timing -nets` option was removed.

Only checkpoint inspection and report/structure comparison ran. No synthesis,
placement, routing, model simulation, programming, or full signoff was run.
Synthesis checkpoints were used for structure, not slack: their clock context
is incomplete when opened alone. Timing conclusions use routed checkpoints.
