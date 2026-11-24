# Rejected v22 synthesis checkpoint readback

The standard synthesis wrapper exits2 on its existing clock guard. Native
synth_design finishes and its checkpoint is preserved. Resource and DSP-property
exports here are useful measurements; this raw synthesis DCP has no loaded
project timing constraints. Its timing/check_timing outputs are therefore
unconstrained and are **not used as candidate timing metrics**. The measurement
collector correctly rejects the missing numerical timing row before writing
any registry changes. Native project clock rejection is recorded in
`../logs/logic-address-synthesis.log`. No clock check was bypassed.

All 48 remaining address-product DSPs have CLK tied to GROUND and CREG=1. The
multiplier's C port may be unused; this property alone does not prove wrong
arithmetic, but it fails the unchanged conservative project clock gate. V23
targets the remaining multipliers rather than weakening that gate.
