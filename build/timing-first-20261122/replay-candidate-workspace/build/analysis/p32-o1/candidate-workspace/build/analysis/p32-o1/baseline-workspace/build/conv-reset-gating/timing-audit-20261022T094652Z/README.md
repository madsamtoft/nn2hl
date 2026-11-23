# Routed reset-gating candidate analysis

Read-only inspection of the user's completed MNIST P=8 dual-port candidate.
WNS is +0.302 ns, compared with the prior dual-port +0.111 ns: +0.191 ns margin.
TNS is 0; WHS is +0.070 ns and WPWS +3.870 ns. These checks are not a claim
of full methodology/CDC or physical-board signoff.

The matching model/parameter identities, precision 32/24, P=8, Mini part
xc7a200tfbv484-2, 100 MHz core clock, Vivado 2026.1 build 6511674,
project settings and default synthesis/implementation commands were checked.
Only output directories and generated RTL differ in recorded build settings.
Generated RTL hashes match identity.json; the current production delivery source
hash matches the candidate source already tested. Full clean Git/source identities
for the historical baseline are not available. Earlier functional verification
used existing simple_mnist_int8 references and synthetic Conv fixtures; no new
functional test or full mnist_int8 reference comparison ran for this inspection.

## New worst path

`stage_2/dispatcher/queues_5/deq_ptr_value_reg[1]` to
`stage_2/lane_4/conv/mac/accumulator_reg/CEA2`.
Data delay 9.263 ns = 1.748 ns cell + 7.515 ns net (81.130% routing).
Ten LUT levels (LUT3=2, LUT4=2, LUT6=6); clock skew +0.070 ns.
The largest net delay on this reported data path is 1.238 ns between the
selected-winner decode and the lane-4 broadcast/grant network.

Dependency: lane-5 FIFO pointer -> FIFO valid -> parameter candidate ->
round-robin selection -> selected/broadcast matching -> lane-4 activation
acceptance -> DSP activation-register clock enable. Lanes share parameter banks,
so a lane's availability can affect another lane's accepted grant.

DSP properties and connections establish AREG=1, BREG=0, MREG=0, PREG=1.
A[0] is driven directly by lane-4's dispatcher activation RAM output. The Conv
activation holding register has been packed into the DSP A register. CEA2 is
that register's enable, rather than the P accumulator's enable. CEP is a separate
net named mac_io_enable. Source: Conv.scala lines 45-49 and 58-61.
Official pin definition: https://docs.amd.com/r/en-US/ug953-vivado-7series-libraries/DSP48E1

There is no timed path for the old state_reg[1]/Q to channel_4_reg[3]/CE query;
see old_reset_path.rpt. The targeted reset dependency is removed from that CE.

Thirty worst paths were queried: eight end at DSP CEA2, seventeen at FF CE
(counter/credit/metadata acceptance), and five at DSP B input data pins.
Fourteen belong to convolution stage 2 and sixteen to convolution stage 0.
The second-worst path (+0.338 ns) starts at lane-3 requant inputValidReg and
ends at lane-5 DSP CEA2 in stage 0, showing downstream readiness traversing the
same shared acceptance network. Not every leading path ends at a MAC enable.

## Next optimization candidate

ConvParameterBanks.scala lines 105-115 reconstruct a per-lane selected vector
from the generic arbiter's binary chosen output. Use a direct one-hot
round-robin winner for broadcast matching and ROM payload selection to avoid
winner encoding followed by decoding. Preserve winner order/history, late reset
gating, same-address broadcasts and one-cycle activation/parameter alignment.
This is a recommendation, not a measured further improvement. A pipelined
alternative would require coordinated activation/parameter/metadata buffering
and would be a larger protocol/latency change.

## Evidence

- worst30.rpt: current leading setup paths.
- old_reset_path.rpt: original endpoint query, no paths found.
- mac_enable.rpt: paths to lane-4 DSP CEA2.
- dsp_properties.rpt and structure.txt: primitive configuration and pin drivers.
- comparison.json: checkpoint hash and measured timing summary.
- vivado.log: checkpoint inspection completed successfully with exit status zero.

No production source or constraints changed. No synthesis, place/route, bitstream
creation or programming was executed. One escalation review timed out; its
permitted retry succeeded. All original reports/checkpoints were preserved.
