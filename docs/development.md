# Current development work

Implemented: single-chain P=1/2/4 execution, banked scalar Conv/Linear/MaxPool,
scalar Softmax fallback, chaining/views, strict references, production UART/PLL
integration and the Mini verification runner. These are not new implementation
tasks. Their evidence has different scopes; see [architecture](architecture.md),
[testing](testing.md) and [FPGA validation status](fpga.md#physical-validation-status).

## Next validation tasks

1. Run the new automation's first fresh Mini Vivado build and single-configuration
   physical smoke test. Software/mocked checks do not establish this result.
   Request an unattended sweep explicitly only after reviewing the smoke report.
2. Inventory matching existing artifacts/references for MLP, denoiser and GAN
   generator. Establish node/model P=1, then P=2/4 comparisons without overwriting
   trusted baselines. Classify unsupported graphs, capacity and timing failures.
3. Produce thesis comparisons from matching source/model/reference/tool identities.
   Preserve cycle boundaries, routed resources, clock/constraints and raw logs.
   Keep UART host timing separate from model execution cycles. Export ignored
   local evidence to a documented archive location.
4. Validate the hosted CI/cold-cache environment. **Dependency gap:** the Python
   setup action installs CI requirements that omit pyserial, although UART tests
   import it. Fix/test that separately; [requirements](requirements.md) gives the
   local workaround. No CI behavior changed during documentation maintenance.

## Deferred scope

P=8 has historical functional evidence but failed routed 100 MHz setup timing;
P=16 has structural evidence only. Further scaling/timing closure requires an
explicit request. Residual graphs/Add, new operators, memory redesign and
arithmetic changes are separate tasks. Preserve exact comparison and protocol
contracts rather than relaxing them to expand reported support.

Original completed milestones, rejected candidates and numerical baselines are
retained in [the archived roadmap](archive/development-roadmap-2026-10-17.md).
Its proposed next steps are historical, not current authorization.
