---
name: review-chisel-inference
description: Review this project's Chisel 3.6.1 elaboration into arithmetic, muxes, storage, pipelines and shared resources. Use for structural hardware reviews, not routine Scala edits or report interpretation alone.
---

# Review Chisel hardware inference

`build.sbt` pins Chisel/compiler plugin 3.6.1, Scala 2.13.14, ChiselTest 0.6.2;
newer APIs/lowering may differ. Trace callers, parameters, interfaces and tests.
Use history to distinguish obsolete abstraction from still-required behavior.
Keep model-specific decisions in artifacts. Consult only relevant
[source/ownership](../../../docs/architecture.md#flow-and-source-boundaries),
[execution constraints](../../../docs/architecture.md#current-execution-constraints)
or [test selection](../../../docs/testing.md#select-tests) sections as needed.

## Elaboration, widths and replication

| Review area | Checks |
| --- | --- |
| Scala vs hardware | `Int`/`BigInt`/`Double`, `if`, loops/collections elaborate; `UInt`/`SInt`/`Bool`, `when`/`Mux` run in hardware. Loops can replicate; methods imply no sharing; constant calculations do not imply runtime floating point. Check host overflow/shifts/constant rounding |
| Width/sign | Trace literals, sign extension, casts/slices, assignments/register types. `+`/`-` keep max operand width; `+&`/`-&` add a bit; multiplication sums widths. Separate signed right shifts from reinterpretation/truncation. Round/saturate before narrowing; preserve intentional wrapping |
| Selection/operators | Static Vec index selects an element; hardware indices infer muxes and dynamic writes decode/enables. Check singleton/non-power-of-two bounds, depth/fanout and replication. Constant multiply/divide/shifts may simplify; runtime operands can be large. Verify lowering in RTL before claiming an implementation |
| Registers/protocol | Count widths/reset/enables/stages; trace accepted beats through bubbles, full stalls, simultaneous drain/refill and reset/restart. Align `laneValid`/`last`/traversal metadata; Bundles provide no buffering. Preserve stable stalled outputs. Distinguish latency, capacity and initiation interval |
| Sharing | Count elaborated `Module(new ...)` instances. Identical parameters do not share hardware; sharing needs arbitration, operand/parameter selection, result routing and ownership with throughput/latency costs. Removing boundaries alone removes no arithmetic/registers. Independent scalar instances need no internal lane abstraction; coordinate/pack streams above them |

## Storage and BlackBoxes, when present

- `SyncReadMem`: trace acceptance, one-cycle response validity, enables, collisions,
  ports and external holds. Disabled reads do not guarantee retained output;
  preserve the project's response contract and keep scheduling/ownership outside
  arithmetic. [Memory contracts](../../../docs/architecture.md#stream-and-memory-contracts)
  distinguish scalar and banked interfaces.
- BRAM/LUTRAM/register inference depends on depth/width, ports, clocks/enables,
  reset and access style. A Vec ROM, `SyncReadMem` or attribute proves no primitive;
  use RTL/synthesis evidence when mapping is the question.
- BlackBoxes: inspect wrapper **and** `src/main/resources/` implementation for
  signedness/widths, parameters, clock/reset, latency and simulation bindings.
  Follow parameters/path resolution through `$readmemh`/load annotations into
  simulation/synthesis; check depth, encoding and availability. Declarations do
  not establish the external implementation or physical resources.

## Evidence and outcome

Start with source; inspect artifacts only to resolve lowering/generation/verification
questions and fix sources. Follow FIRRTL/Verilog locators/hierarchy into cells,
utilization or timing endpoints where available; lowering/flattening can rename them.

Separate required behavior from removable abstraction. Give affected files/tests
and before/after state, arithmetic, handshake, parameters and replication. Preserve
P=1 behavior; scalar replication alone establishes no executor P support. Label
equivalence as source reasoning, simulation or formal proof.

Fewer modules do not prove fewer LUT/FF/DSP or better timing. Measured claims need
[matching comparison identities](../../../docs/fpga.md#reproducible-comparisons),
with synthesis estimates distinct from routed results. Do not launch Vivado just
for source cleanup. Load specialized skills only at a real scope boundary:
`debug-reference-mismatch` for numerical divergence, `analyze-timing` for a reported
critical path, `vivado-synth` for synthesis/mapping, `vivado-analysis` for reports.
Their paths are `.agents/skills/<name>/SKILL.md`; check availability first.

## Official references, only for unresolved questions

Current explanation pages may differ from 3.6.1: confirm version-sensitive details
with the [3.6.1 API](https://javadoc.io/doc/edu.berkeley.cs/chisel3_2.13/3.6.1/index.html),
[official API index](https://www.chisel-lang.org/api) or
[tagged source](https://github.com/chipsalliance/chisel/tree/v3.6.1).

- Arithmetic/selection: [widths](https://www.chisel-lang.org/docs/explanations/width-inference), [muxes](https://www.chisel-lang.org/docs/explanations/muxes-and-input-selection).
- Storage/external RTL: [memories](https://www.chisel-lang.org/docs/explanations/memories), [BlackBoxes](https://www.chisel-lang.org/docs/explanations/blackboxes).
- Elaboration/protocol: [Scala vs Chisel](https://www.chisel-lang.org/docs/explanations/chisel-type-vs-scala-type), [interfaces](https://www.chisel-lang.org/docs/explanations/interfaces-and-connections).
