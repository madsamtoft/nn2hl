# Documentation

Start with the [project README](../README.md), then use one subject guide:

| Subject | Authoritative guide |
| --- | --- |
| Tools, versions, environment and platform setup | [Requirements](requirements.md) |
| QAT, ONNX export, models and artifact identities | [Training](training.md) |
| Operators, scheduling, memory, streams, parallelism and quantization | [Architecture](architecture.md) |
| Test selection, references, provenance and simulator resources | [Testing](testing.md) |
| Mini board, clock/reset, Vivado, programming and UART verification | [FPGA operation](fpga.md) |
| WSL2 Ubuntu with Windows Vivado 2026.1 | [WSL2 Vivado workflow](WSL2_VIVADO_WORKFLOW.md) |
| ONNX to FPGA, with model/P/dual-port combinations | [End-to-end walkthrough](ONNX_TO_FPGA.md) |
| Synthetic fixtures, suite/report guards and hosted workflow | [CI](ci.md) |
| Unfinished validation tasks and deferred scope | [Development](development.md) |

[AGENTS.md](../AGENTS.md) is development guidance for agents, not a second
onboarding guide. [Thesis bibliography notes](../notes/RELATED_WORKS.md) remain
research context rather than implementation/support claims.

[Historical evidence](archive/README.md) retains numerical baselines, timing
comparisons, bitstream hashes and investigation records. It is separate from
current operation; archived commands may depend on removed source or profiles.
The [documentation audit](documentation-audit.md) records every original file's
disposition, preservation destinations and validation/counts.
