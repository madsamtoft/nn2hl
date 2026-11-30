# Documentation

Choose the relevant subject and section; these guides are not prerequisite reads.
The [project README](../README.md) provides onboarding; the
[source entry points](architecture.md#flow-and-source-boundaries) map component
responsibilities without requiring the full architecture guide.

| Subject | Authoritative guide |
| --- | --- |
| Tools, versions, environment and platform setup | [Requirements](requirements.md) |
| QAT, ONNX export, models and artifact identities | [Training](training.md) |
| Operators, scheduling, memory, streams, parallelism and quantization | [Architecture](architecture.md) |
| Planned Conv/Linear MAC and requantize DSP sharing | [Shared arithmetic resources](shared-arithmetic-resources.md) |
| Test selection, references, provenance and simulator resources | [Testing](testing.md) |
| Mini board, clock/reset, Vivado, programming and UART verification | [FPGA operation](fpga.md) |
| WSL2 Ubuntu with Windows Vivado 2026.1 | [WSL2 Vivado workflow](WSL2_VIVADO_WORKFLOW.md) |
| ONNX to FPGA, with model/P/dual-port combinations | [End-to-end walkthrough](ONNX_TO_FPGA.md) |
| Synthetic fixtures, suite/report guards and hosted workflow | [CI](ci.md) |
| Unfinished validation tasks and deferred scope | [Development](development.md) |

For local work, jump directly to [stage grouping](architecture.md#capabilities-and-grouping),
[banking/commit](architecture.md#activation-banking-and-completion),
[parameter ROMs](architecture.md#parameter-rom-partitioning),
[test commands](testing.md#select-tests), [reference preflight](testing.md#provenance-preflight-and-legacy-compatibility),
[native compiler resources](testing.md#native-compiler-memory-and-concurrency),
[UART recovery](fpga.md#serial-transactions-and-recovery),
[project portability](fpga.md#project-paths-and-runtime-portability) or
[VM memory diagnosis](fpga.md#worker-threads-and-vm-memory-diagnosis).
Use `rg -n '^#{1,3} ' <guide>` to locate other sections, then read the needed range.

[AGENTS.md](../AGENTS.md) is development guidance for agents, not a second
onboarding guide. [Thesis bibliography notes](../notes/RELATED_WORKS.md) remain
research context rather than implementation/support claims.

[Historical evidence](archive/README.md) retains numerical baselines, timing
comparisons, bitstream hashes and investigation records. It is separate from
current operation; archived commands may depend on removed source or profiles.
The [documentation audit](documentation-audit.md) records every original file's
disposition, preservation destinations and validation/counts.
