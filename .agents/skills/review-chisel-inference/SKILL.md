---
name: review-chisel-inference
description: Review how this project's Chisel 3.6.1 source elaborates into hardware, including arithmetic widths, muxes, memories, pipelines, resource sharing and obsolete module boundaries. Use for hardware-inference or structural architecture reviews, rather than routine Scala edits or report interpretation alone.
---

# Review Chisel hardware inference

Target `build.sbt`: Chisel/compiler plugin 3.6.1, Scala 2.13.14 and ChiselTest 0.6.2. Do not assume newer Chisel APIs or lowering behavior. Read `docs/architecture.md` for ownership and execution constraints; follow `docs/testing.md` for validation. Keep model-specific decisions in model data.

## Review the hardware contract

Trace callers, constructor parameters, interfaces and tests before proposing a structural change. Use Git history when deciding whether an abstraction is obsolete; distinguish its original purpose from behavior still required today.

- Separate Scala `Int`/`BigInt`/`Double`, `if`, loops and collection operations at elaboration from Chisel `UInt`/`SInt`/`Bool`, `when` and `Mux` at runtime. Scala loops can replicate hardware; Scala methods do not imply resource sharing. Constant calculations generate constants, not runtime floating-point arithmetic. Check host-language overflow/shift limits and constant rounding too.
- Derive widths along each arithmetic path, including literal widths, sign extension, casts, slices, assignments and register types. `+`/`-` retain the maximum operand width; `+&`/`-&` add a bit; multiplication sums operand widths. Distinguish signed arithmetic right shifts from bit reinterpretation and explicit truncation. Verify rounding and saturation before narrowing; preserve intentional wrapping.
- Static Vec indexing selects a known element; a hardware index generally generates selection muxes, and dynamic writes generate decode/enables. Check index range, singleton/non-power-of-two dimensions, mux depth/fanout and replicated arithmetic. Constant multiplication, division and shifts can simplify; runtime operands may infer large operators. Establish actual lowering in emitted RTL before claiming a particular implementation.
- Count source registers and their widths, reset values, enables and pipeline stages. Trace accepted beats through bubbles, full-buffer stalls, simultaneous drain/refill and reset/restart. Keep `laneValid`, `last` and traversal metadata aligned with payload; interface Bundles alone do not provide buffering. Preserve stable valid outputs under backpressure and distinguish latency, capacity and steady-state initiation interval.
- Count `Module(new ...)` instances after elaboration. Constructor parameters specialize each instance; identical parameters do not promise shared hardware. Sharing arithmetic requires explicit arbitration, operand/parameter selection and result routing, with latency/throughput and ownership costs. Removing a module boundary alone does not remove arithmetic or registers. Future independent scalar instances need no internal lane abstraction, but stream packing/coordination still belongs at an appropriate architectural level.

## Inspect storage only when the path uses it

- For `SyncReadMem`, trace request acceptance, one-cycle response validity, read enables, collision behavior, port count and any external hold registers. A disabled read does not promise retained output. Preserve the project's memory-response contract; do not move tensor ownership or scheduling into arithmetic operators.
- BRAM/LUTRAM/register mapping depends on depth/width, ports, clock/enables, reset and read/write style. A Vec ROM, a `SyncReadMem`, or an attribute is not proof of a physical primitive. Check relevant RTL and synthesis evidence when mapping is the question.
- For BlackBoxes, inspect both the Scala wrapper and `src/main/resources/` implementation: port signedness/widths, parameter types/values, clock/reset, latency and simulation bindings. Follow initialization files from model parameters through path resolution and `$readmemh`/memory-load annotations into simulation and synthesis. Check depth, encoding and file availability. BlackBox declarations do not themselves establish the external implementation or inferred resources.

## Evidence and outcome

Start with source. Inspect generated artifacts only to resolve a lowering, generation or verification question, and fix their sources. Map Scala expressions/registers through emitted FIRRTL/Verilog source locators and hierarchy to Vivado cells, utilization or timing endpoints when evidence exists; names and hierarchy can change during lowering/flattening.

Report necessary behavior separately from removable abstraction, with required files/tests and a before/after comparison of state, arithmetic, handshake, parameters and replication. Preserve current P=1 support; scalar replication is not evidence that the executor supports P>1. State whether equivalence is reasoned from source, simulated, or formally checked.

Separate structural conclusions from measured FPGA claims. Fewer source modules do not establish fewer LUTs/FFs/DSPs or better timing. For a performance claim, compare matching artifacts, precision, configuration, tool version, target, constraints and flow stage; label synthesis estimates separately from routed results. Do not launch Vivado merely to justify a source cleanup.

Load specialized project skills only when the task crosses their boundary: `debug-reference-mismatch` for numerical divergence, `analyze-timing` for an actual critical path, `vivado-synth` for synthesis strategy/primitive mapping, and `vivado-analysis` for report interpretation. Use the root AGENTS table for their paths; do not load all of them by default.

## Official references, on demand

Consult only the reference needed for an unresolved question. The explanation pages track current Chisel; confirm version-sensitive details against the [3.6.1 API](https://javadoc.io/doc/edu.berkeley.cs/chisel3_2.13/3.6.1/index.html), reached from the [official API index](https://www.chisel-lang.org/api), or [tagged 3.6.1 source](https://github.com/chipsalliance/chisel/tree/v3.6.1).

- Arithmetic/selection: [width inference](https://www.chisel-lang.org/docs/explanations/width-inference), [muxes](https://www.chisel-lang.org/docs/explanations/muxes-and-input-selection).
- Storage/external RTL: [memories](https://www.chisel-lang.org/docs/explanations/memories), [BlackBoxes](https://www.chisel-lang.org/docs/explanations/blackboxes).
- Elaboration/protocol: [Chisel versus Scala types](https://www.chisel-lang.org/docs/explanations/chisel-type-vs-scala-type), [interfaces](https://www.chisel-lang.org/docs/explanations/interfaces-and-connections).
