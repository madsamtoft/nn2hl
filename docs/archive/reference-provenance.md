# Reference provenance validation record

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

Implemented 2026-10-17. The shared validator is
[`verification.reference.provenance`](../../verification/reference/provenance.py),
used by CI and ordinary Scala node/model verification. The full
[policy, legacy rules and replay commands](../testing.md#provenance-preflight-and-legacy-compatibility)
are in the verification guide.

## Changes and entry points

- `generate_reference.py` emits additive v2 manifests with explicit indices and
  hashes for all model/node HEX files, preserving the numerical formats and
  existing metadata. Stale generated pairs are pruned; interrupted generation
  leaves an invalidating marker. Unrelated debugging files are preserved.
- `ModelReferenceTest` validates the entire declared cohort before constructing
  node simulations and decodes each requested node pair before elaboration.
  Exact canonical indices replace the former sorted-first-pairs selection.
- `ModelTopTest` preflights once and retains decoded vectors for its ordinary
  and stress cases. No simulation clocks are added.
- `ci.check_references` reuses the same identity checks for both source corpora
  before its separate, exact numerical comparisons. Its reviewed Softmax arrays
  and rejection of all other differences remain unchanged.

Strict checks cover current model/ONNX/parameter identities, parameter filename
sets, model and node reference sources, both precision values, ONNX policy,
cohort size and indices, vector hashes and file/directory inventories.
Each resolved file path is hashed once per preflight; independent entry points
perform fresh checks. Scala invokes the standard-library-only CLI with a
60-second bound, checks its returned model/source/status, and avoids pipe-buffer
deadlock when collecting reports.

## Positive and negative verification

| Selection | Result |
| --- | --- |
| Python reference/generation/provenance suites | **37/37 pass** |
| Scala `testutil.ReferenceSourceSpec` | **7/7 pass**, including selected-source forwarding in an ONNX-mode fork |
| CI workflow/runner Python tests | **8/8 pass** |
| Make orchestration tests | **8/8 pass**, including verification-only selection without training |
| Strict CI mixed-chain workflow at P=1 | **14/14 pass**: loader, 11 expanded nodes, ordinary model and protocol stress |
| Default strict ordinary MNIST workflow with old manifest | **Expected rejection before simulation**, not a numerical failure |

Positive cases exercise complete manifests, exact prefix requests and source
isolation. Negative cases cover changed parameters/JSON/ONNX, wrong precision or
source, missing/empty/modified vectors, stale indices, zero-padding aliases,
duplicate JSON keys, duplicate/gapped index lists, missing digests, node-name
collisions, malformed metadata, interrupted generation, unknown/incomplete v2
schemas and legacy opt-in boundaries. A corrupt trillion-index declaration fails
without allocating a count-sized list. A CLI test disables site packages to
establish that numerical/training dependencies are unnecessary for preflight.
Generation regressions also cover shrinking cohorts, obsolete nodes, preserved
foreign files, failed generation and nonpositive counts.

### Saved MNIST comparisons without regeneration

All saved MNIST files were retained, including its seed-42, one-vector manifest.
That historical manifest binds model/ONNX/parameters/precision but lacks vector
hashes and explicit indices. It is therefore **not fully provenance-validated**.
Each comparison explicitly enabled `nn2hl.allowLegacyReferences=true`; logs
identify `UNVERIFIED legacy compatibility` and the missing guarantees.
All available identities and the complete canonical file layout still pass.

| P | Saved integer node cases | Ordinary model case | Model cycles |
| ---: | --- | --- | ---: |
| 1 | 16/16 pass | Pass | **4,701,797** |
| 2 | 16/16 pass | Pass | **2,346,486** |
| 4 | 16/16 pass | Pass | **1,173,628** |

These 51 configured cases use the identical artifact/reference files. The model
cycle counts exactly match the accepted baseline. Stress was deliberately
excluded from these cycle comparisons using the `reference` test-name filter;
strict CI separately exercises the complete-model stress case.

The small existing CI chain's two source cohorts were recomputed using their
existing artifacts, seed and precision because the old manifests lacked vector
attestation. **All 96 CI HEX files stayed byte-identical**; only their manifests
were upgraded. This proves the new strict path using actual generator output
without relabeling unverified old bytes or regenerating trained model artifacts.
Reference and hardware arithmetic were not changed.

## Evidence and remaining limits

Logs, exact MNIST commands, JUnit copies, original identities, old CI manifests,
source snapshots and `acceptance.json` are preserved in
`build/reference-provenance/`. These ignored local artifacts need separate
archival when sharing the results. Existing MNIST files, production source and
preexisting generated SystemVerilog hashes remain unchanged. No FPGA build,
constraint change or P=8/P=16 development was performed.

Legacy comparisons remain explicitly partial until a fresh attested reference
cohort is generated. Provenance validates consistency with the manifest, not
manifest authenticity or the reference algorithm's correctness. Artifacts and
vectors must remain immutable during simulation; preflight is not a continuous
file monitor. Integer equality, reviewed ONNX differences, broader model/layout
coverage and FPGA/board validation remain separate concerns. Hosted CI and a
cold-cache platform run were not executed locally.
