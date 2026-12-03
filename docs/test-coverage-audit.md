# Scala unit and integration test coverage audit

Audit date: **2026-10-29**. Source snapshot: **`d06ea7718f3781a02b83ab9411d0b8dcadab22a0`**. Scope: every Scala source under `src/test/scala`, current execution paths, `build.sbt`, Make orchestration/includes, `ci/`, GitHub workflow/composite actions, fixtures, transfer helpers, reference generators and retained local results. This is an investigation; no test, hardware, workflow or numerical reference was changed. No simulation, sbt compilation, full regression, Vivado run or device programming was performed for this audit.

The suite has strong numerical, address, handshake and ownership checks, but pays repeatedly for hardware elaboration and native compilation. The highest-confidence savings come from **running multiple stimulus schedules through one already compiled DUT**, consolidating shape-only scalar tests, and avoiding a second identical integer/ONNX P=1 chain build. Some existing Conv stress verification targets the superseded direct-window parameter-arbitration path; it must not be credited to buffered Conv.

There are **47 ScalaTest suites: 44 non-model suites with 421 statically registered cases, plus three artifact-dependent suites**. For the deterministic CI models, the model job registers 55 more case executions across five configurations: **476 case executions and 59 suite executions per workflow**. These are source-derived counts, not a new passing-run claim. Parameterized ScalaTest cases can contain several hardware builds and several inferences; those are counted separately below.

The reported **over-90-minute GitHub Actions duration is user-supplied**. Current `scala` has a 90-minute job timeout and `models` a 30-minute timeout, on separate runners after `fixtures`; no successful current unit job can itself run longer than its timeout. Workflow elapsed time, aggregate billed runner time and time spent across retries are different. Hosted run retrieval was attempted read-only: the connected GitHub API returned 404 for this repository’s Actions runs and local `gh` could not connect. Therefore no hosted job ID, current per-case time or definitive hosted critical-path decomposition is asserted here. Retained **local** October 28 logs provide a useful measured baseline, with explicit revision/architecture limits in E.

## A. Test inventory

### Reading the inventory

Levels: **H** = Scala/Python host logic, **U** = focused hardware unit, **I** = hardware subsystem integration, **E** = complete inference/transport path, **S** = structural elaboration assertions. Classifications follow the actual harness: `LinearTest`, `MaxPoolTest` and `SoftmaxTest` include real shared memory and traversal and are integrations, despite their operator package. `ModelTopTest` is model-level, while the tiny `FPGATop` UART cases are transport-to-model end-to-end simulation. Neither is a physical board test.

Unless A1 specifies otherwise:

- Every `test(new ...)` constructs/elaborates a DUT and lowers it for simulation. **CI selects Verilator**: SystemVerilog generation, Verilator translation, separate C++/PCH compilation/linking, then simulation. A direct helper-based sbt invocation without `-Dsimulator` selects **Treadle** and still elaborates/lowers hardware, without native C++ compilation. This is one selectable backend, **not two CI executions**. `ConvThroughputSpec` bypasses the selector and always selects Verilator; dual-port memory behavioral cases explicitly force it.
- **H** cases generate no hardware; **S** cases emit CHIRRTL (and the bank structure case also SystemVerilog), without native compilation or simulation. Mixed suites distinguish these cases individually. Native backend artifact assertions run only when Verilator is selected.
- Hardware parallelism is explicitly listed in A1. Operator cores are scalar; P>1 integration means replicated scalar lanes, not internal vector arithmetic. The global `-Dparallelism=1` on the unit runner does **not** suppress internally enumerated P=2/4/8 cases.
- Only `ModelReferenceTest` and `ModelTopTest` load external numerical HEX reference cohorts, with strict manifests. `ParameterAddressSpec` additionally loads a **golden trace-hash resource**, not numerical vectors. Resource JSON models/parameter ROM HEX in other suites are fixtures, not external expected-output vectors. `InputQuantizerSpec` obtains expected tensors/LUTs from a disposable Python QAT/export/extraction/integer-reference fixture; it does not use the ordinary manifest-preflight path for that temporary fixture.
- `RandomTestUtils` is a single mutable `scala.util.Random(42)`. Fixed seeds do not guarantee identical samples across changed suite construction/order or different filtering; per-suite fork isolation helps. Bank-memory stress uses a local seed `42+P`; divider cases use local seed 42. Most generator tests use deterministic coordinate/formula inputs, not random samples.
- `sendTensor` drives packed prefix masks and stable pending packets with bounded load progress. `receiveTensor` asserts **every output lane mask, active value and tensor-final last** on accepted packets, with a drain bound. It does not deliberately inject long periodic stalls. `transferTensor` is bounded, concurrent input/output, **output always ready**. Using it is not direct backpressure coverage. A helper timeout estimate is not an expected cycle-performance assertion.
- CI passes `nn2hl.verify=true`, F=32 requantization and F=24 Softmax. Some suites scope verification/profiling explicitly. Generated verification assertions are additional monitors; a behavior is not directly tested merely because an assertion exists without its trigger being reached.

The seven `ParallelConvSpec` geometries, indexed by the individual case names, are `Window(IC,OC,H,W,K,stride,padding)`:

| Case | Geometry | Distinguishing condition |
| --- | --- | --- |
| C0 | (2,3,5,7,3,1,1) | Overlapping odd planes; row/channel crossing; partial channel group |
| C1 | (3,3,5,7,2,2,0) | Stride and channel-spaced destination |
| C2 | (2,5,3,3,3,1,0) | Single output position, several channel groups |
| C3 | (1,2,1,1,1,1,0) | Singleton reductions/ROMs, OC<P |
| C4 | (2,3,1,2,1,2,3) | Entirely padded windows |
| C5 | (2,6,7,9,2,3,1) | Skipped rows and partial channel group |
| C6 | (2,3,2,3,5,2,3) | Kernel larger than input; multiple padded cache rows |

The five fixed `RequantizeTest` main configurations are `(shape,inputWidth,outputWidth,scale,outputZeroPoint)`: `([1],32,8,.003081979585335545,0)`, `([10],32,8,.0002901242775900826,0)`, `([2,3],32,8,.01,0)`, `([2,3,4],32,8,.005,0)`, `([4,4],16,8,.1,5)`. Precision comes from the selected system property except the explicit F=2/F=8 boundary cases.

The catalog’s source/configuration/assertion columns, together with the defaults above, record each case’s module, level, inputs, P, backend, hardware generation and reference dependence. Section C supplies the overlap assessment for these cases; sharing a module is not treated as proof of redundancy.


### A1. Suite registry

| Suite and source | Cases | Level / hardware | Input, simulator and generation configuration |
| --- | ---: | --- | --- |
| [controller.ConvChannelAddressSpec](../src/test/scala/controller/ConvChannelAddressSpec.scala) | 1 | I: WindowControl + MemoryHandler + StoredConv | P=1; IC=1 OC=2 H=W=4 K=2; weights 1/2; input 0..15; periodic writer stalls; VCD |
| [controller.LaneTraversalSpec](../src/test/scala/controller/LaneTraversalSpec.scala) | 16 | U: LaneTraversal(PoolWindow) | P=1/2/4/8 × four pool geometries: spaced rectangular overlap, large strides, empty assignments, entirely padded windows; two traversals, independent periodic lane advances |
| [controller.LayerMemorySpec](../src/test/scala/controller/LayerMemorySpec.scala) | 2 | I: MemoryHandler + traversal + real TensorMemory | P=1; Conv IC=OC=2 H2 W3 K3 pad1; Pool 1x2x2 K2 pad1; every seventh tap held; VCD off |
| [controller.PoolAddressSpec](../src/test/scala/controller/PoolAddressSpec.scala) | 6 | U: PoolControl | P=1; six PoolWindows: (3,4,5)/K3x2/pads(1,2,0,1)/stride1/spacing32; (2,5,7)/K2x3/stride3x4/pads(0,0,1,2); singleton; fully padded; 32x28x28 and 64x14x14/K2/stride2; VCD off |
| [controller.ReadLayoutSpec](../src/test/scala/controller/ReadLayoutSpec.scala) | 5 | U: WindowControl / PoolControl / SequentialTraversal | P=1; logical 9-value blocks, physical stride16; packed/spaced; repeated passes; VCD off |
| [controller.SharedWindowControlSpec](../src/test/scala/controller/SharedWindowControlSpec.scala) | 1 | U: one configurable WindowControl | P=1; five geometries and reverse order in one hardware instance: 1/1/8/8/K3/s1/p0,2/2/3/5/K3/s2/p1,1/3/2/4/K1,3/1/2/2/K3/p2,singleton; VCD |
| [controller.WindowControlSpec](../src/test/scala/controller/WindowControlSpec.scala) | 1 | U: WindowControl + combinational identity Vec | P=1; 1x8x8 K3 stride1 no pad; 324 taps; VCD |
| [fpga.InputQuantizerSpec](../src/test/scala/fpga/InputQuantizerSpec.scala) | 6 | U/I: InputQuantizer LUT; BytesToTensor + real ModelTop | Three disposable calibrated QAT exports via Python seed 7 (no training/data download); three LUT unit builds; integration first fixture P=1/2/4,784 input/10 output; no VCD; suite subprocess generation once |
| [fpga.TensorUartBridgeSpec](../src/test/scala/fpga/TensorUartBridgeSpec.scala) | 15 | I: TensorUartBridge / byte packer / serializer / UART cores | Fast800Hz/100baud=8clocks/bit; P=1/2/4 plus focused P4 and P1 errors/resets; exact TX every bit; no VCD |
| [fpga.UartSpec](../src/test/scala/fpga/UartSpec.scala) | 6 | U/H: UartRx / UartTx / UartTiming | RX 50MHz/div434 and 100MHz/div868 at 115200; TX100MHz; fast800/100 error case; no VCD |
| [generator.BankedReadDispatcherSpec](../src/test/scala/generator/BankedReadDispatcherSpec.scala) | 10 | U/I: BankedReadDispatcher; final family with real fabric | P=1/2/4/8 stress; P=2/4/8 reservation/reset and fabric broadcast; 25 requests/lane or9 real broadcasts; delayed ordered replies; slots 4/8; no VCD |
| [generator.DirectMemoryReadSpec](../src/test/scala/generator/DirectMemoryReadSpec.scala) | 2 | I: MemoryHandler + SequentialTraversal + TensorMemory | P=1, capacity 8, exact values0..7 or10..17; VCD |
| [generator.SchedulingPlanSpec](../src/test/scala/generator/SchedulingPlanSpec.scala) | 10 | H: SchedulingPlan / NodeSemantics / LaneWork / LaneCompletion | No hardware/simulator; fixture JSON+parameters; host P=1/2/4 × elements1/3/5/9; chain/view toggles |
| [generator.MemoryHandlerSpec](../src/test/scala/generator/MemoryHandlerSpec.scala) | 1 | I: MemoryHandler two TensorMemory buffers | P=1; capacity 32, width 16, load4; packed length 3 then addressed length 2/stride16; two runs; VCD |
| [generator.ModelReferenceTest](../src/test/scala/generator/ModelReferenceTest.scala) | N (CI chain11; Softmax1) | U/I: NodeTop stream core or OperatorStorage at P1; isolated production ModelExecutor at P>1 | Dynamic one case per expanded node; selected model/P/source; CI11 chain nodes or1 softmax;2 external vectors each; strict whole-cohort preflight once/suite; VCD; System.gc per node |
| [generator.SharedConvSpec](../src/test/scala/generator/SharedConvSpec.scala) | 3 | I/S: ModelExecutor shared scalar WindowControl | P=1; shared_conv two Conv shapes, channel_address fixture; two inputs/runs; VCD simulated cases |
| [generator.StoredConvSpec](../src/test/scala/generator/StoredConvSpec.scala) | 1 | I: ModelExecutor unchained Conv→Requantize | P=1, tiny_conv resource, 4x4 input/K2, two different inputs; VCD |
| [memory.BankedActivationMemorySpec](../src/test/scala/memory/BankedActivationMemorySpec.scala) | 49 | U/I/S: BankedActivationMemory + physical port probes; scalar adapter | Behavioral P/dual=(1,F),(2,F),(4,F),(8,F),(2,T),(8,T); capacities max(17,P²+1),4P²+1,max(31,P²+1),1; slots 4/2/1; seed 42+P; 16-bit data; Verification on; dual cases force Verilator; no VCD |
| [memory.ParameterMemorySpec](../src/test/scala/memory/ParameterMemorySpec.scala) | 6 | U: ParameterMemory + real ParameterMemoryBank Verilog ROM | P independent; (bits,depth)=(8,1),(32,912),(8,4097),(8,65537),(8,466944),(8,715008); deterministic address-sensitive contents; no VCD |
| [memory.TensorMemoryTest](../src/test/scala/memory/TensorMemoryTest.scala) | 3 | U: TensorMemory | P=1; capacity 10/8-bit or32/32-bit addressed; length 2 clear-response case; VCD first two |
| [model.MemoryHandlerOperatorsSpec](../src/test/scala/generator/MemoryHandlerOperatorsSpec.scala) | 1 | I: ModelExecutor Linear and scalar Softmax fallback | One ScalaTest case invokes SIX simulations: withSoftmax=false/true × P=1/2/4; K3,N2 identity-selection weights; two runs; VCD |
| [model.ModelLoaderTest](../src/test/scala/model/ModelLoaderTest.scala) | 1 | H: ModelLoader | Selected artifact default simple_mnist_int8; each model CI invocation, independent of P/source; no simulator |
| [model.ParallelConvSpec](../src/test/scala/generator/ParallelConvSpec.scala) | 46 | U/I/S: BufferedConvStage + BufferedConvControl + ConvWindowStorage; legacy feeder component | P=1/2/4/8; seven geometries C0..C6 below; deterministic signed inputs/weights, INT32-extreme biases; tailed cases ReLU→round1/65536; no VCD |
| [model.ParallelExecutionSpec](../src/test/scala/generator/ParallelExecutionSpec.scala) | 32 | I/S: ModelExecutor/BankedModelExecutor/BankedStageScheduler | Main P=1/2/4/8 × poolF/T × stallsF/T; 257 sequential elements or105→63 pool; two changed-input runs; profiling for banked metrics; no VCD |
| [model.ParallelLinearSpec](../src/test/scala/generator/ParallelLinearSpec.scala) | 31 | U/I/S: LinearParameterBanks / LaneLinear / ModelExecutor / BankedStageScheduler | P=1/2/4/8; deterministic signed data, biases near INT32 limits; complete-model tails round1/65536 then ReLU; no VCD |
| [model.QuantizationTransitionSpec](../src/test/scala/model/QuantizationTransitionSpec.scala) | 4 | U/I: Requantize; JSON loader + ModelExecutor | P1; three exhaustive8-bit conversions, ready periodic; transition graph8 elements/two requests; no VCD |
| [model.SequentialExecutionSpec](../src/test/scala/generator/SequentialExecutionSpec.scala) | 5 | I: ModelExecutor or StageScheduler scalar chains | P=1; pool or sequential prefix, views/int16 tail; Conv chain resource; 17-element two-round/Tanh chain; VCD first two |
| [model.TensorViewSpec](../src/test/scala/model/TensorViewSpec.scala) | 6 | I: SchedulingPlan + ModelExecutor alias/compaction traversal | Main P1 helper with input bubbles, three-cycle output holds, two requests then held-output reset/reload; spaced Linear case also P=2/4 × viewsF/T; no VCD |
| [operators.ConvSerialSpec](../src/test/scala/operators/ConvSerialSpec.scala) | 1 | I: OperatorStorage traversal + MemoryHandler + StoredConv | P1,IC2 OC2 H=W3 K2; weights+1/-1,bias0/5; input 0..17; no VCD |
| [operators.ConvTest](../src/test/scala/operators/ConvTest.scala) | 1 | U/I: StoredConv scalar arithmetic + real parameter ROMs | P1,3x3,K2 diagonal1,0,0,1,bias0; manually supplied taps; VCD |
| [operators.ConvThroughputSpec](../src/test/scala/operators/ConvThroughputSpec.scala) | 1 | I: ConvChannelAddressHarness used by controller suite | P1,IC1 OC2 H=W4 K2; input 1..16, weights1/2; FORCED Verilator without selector; VCD and fixed target |
| [operators.FlattenTest](../src/test/scala/operators/FlattenTest.scala) | 10 | U: Flatten(8) identity stream | P1;4 fixed C/H/W=(2,2,3),(1,1,1),(1,2,4),(3,1,2)+6 seeded random C1..4/H,W1..6;10 tensors each; VCD |
| [operators.LinearTest](../src/test/scala/operators/LinearTest.scala) | 10 | I: StoredLinear + OperatorStorage real RAM | P1; fixed K/N=(1,1),(3,2),(4,3) +7 seeded random1..16 pairs; signed8-bit inputs/weights and 32-bit biases;10 transactions/build; VCD |
| [operators.MaxPoolTest](../src/test/scala/operators/MaxPoolTest.scala) | 5 | I: MaxPool + PoolControl + OperatorStorage | P1; 8-bit deterministic inputs;5 separate builds; no VCD |
| [operators.ParameterAddressSpec](../src/test/scala/operators/ParameterAddressSpec.scala) | 15 | U/I: external Conv/Linear cores or observed StoredConv/StoredLinear ROMs | P1; external taps 1/3;6 stored Conv geometries;4 stored Linear geometries; resource parameter-address-traces.txt; no VCD |
| [operators.ReLUTest](../src/test/scala/operators/ReLUTest.scala) | 10 | U: ReLU(32) combinational scalar stream | P1;5 fixed shapes[1],[4],[2,3],[2,3,4],[1,8,26,26]+5 seeded random rank1..4 dims1..5;24 tensors/build; signed32-bit random; VCD |
| [operators.RequantizeTest](../src/test/scala/operators/RequantizeTest.scala) | 27 | U: two-stage elastic Requantize | P1;20 configs=5 fixed+15 seeded random(rank1..4,dims1..4,iw8..32,ow1..6,scale 0..1,zp0); fixed includes16→8/.1/zp5;200 random tensors+constant edge tensors/config; VCD main+uncentered exhaustive |
| [operators.ReshapeTest](../src/test/scala/operators/ReshapeTest.scala) | 11 | U: Reshape(8) identity stream | P1;5 fixed input/output shapes plus 6 random[a1..4,b1..5,c1..5]→[ab,c];10 tensors each; VCD |
| [operators.SoftmaxTest](../src/test/scala/operators/SoftmaxTest.scala) | 10 | I: Softmax scalar + multi-pass storage traversal | P=1/reductionWidth1; shape[N],axis0; N=1/4/10/13 scales.1/.1/.05/.02 plus 6 seeded random N1..32,scale∈{.01,.02,.05,.1};outScale1/127,zp0,F24 default;10 tensors/build; VCD |
| [operators.TanhTest](../src/test/scala/operators/TanhTest.scala) | 11 | U: Tanh(8,8) quantized LUT | P1; fixed(scaleIn,scaleOut)=(.5457602143287659,.007843113504350185),(.1,1/127),(.05,1/127),(.1,1/127);6 random scales.01..1/.005...02;24 tensors each; zp0; VCD main family |
| [operators.common.DivideRoundEvenSpec](../src/test/scala/operators/common/DivideRoundEvenSpec.scala) | 4 | U: iterative unsigned DivideRoundEven | Widths(numerator,denominator,quotient)=1/1/1,8/5/8,7/9/8,33/30/8; seed 42 per config; exhaustive when nw≤8,dw≤5 (7936 pairs at 8/5); else boundary+300 random distinct |
| [operators.common.MACTest](../src/test/scala/operators/common/MACTest.scala) | 7 | U: MAC | Width pairs8/16,8/32,16/32 deterministic extremes plus 4 seed 42 random cases at production8/32; random product case VCD |
| [testutil.ReferenceSourceSpec](../src/test/scala/testutil/ReferenceSourceSpec.scala) | 8 | H: TestUtils source selection + ReferenceUtils Python provenance | No hardware/simulator; temporary1-vector corpus and manifests; standard-library Python subprocess; no trusted cohort changes |
| [testutil.SimulationBackendSpec](../src/test/scala/testutil/SimulationBackendSpec.scala) | 2 | H/U: SimulationBackend selector + BackendProbe native build | One host check and one 8-bit registered module; custom context-probe header/target; no VCD |
| [testutil.TensorTransferSpec](../src/test/scala/testutil/TensorTransferSpec.scala) | 4 | U: test-only TransferProgressProbe + TestUtils load/drain | P=1/8-bit; four small hardware builds with readyAfter100/3/0 and 0 or2 outputs; no VCD |
| [top.InferenceCyclesSpec](../src/test/scala/top/InferenceCyclesSpec.scala) | 15 | I/E: ModelTop counter; FPGATop UART wrapper | Tiny disposable identity Requantize or view-only JSON; P=1/2/4; elements5/17; UART fast800/100, rawF/T; no VCD |
| [top.ModelTopTest](../src/test/scala/top/ModelTopTest.scala) | 1 | E: ModelTop complete network | Selected artifact/P/source; CI2 vectors per build; P=1/2/4 integer chain, P1 ONNX chain, P1 integer Softmax; no VCD |

### A2. Individual case catalog

Each row below is one registered ScalaTest case, with loop parameters expanded. Names are the text after `should`; ScalaTest also prepends its `behavior of` label where present. Source links point to the registration line. Random configuration names retain symbolic dimensions and a unique test index: their values depend on the seeded helper’s consumption during suite construction; the domains and repetitions are in A1. This avoids treating a historical discovery order as the current one.

The catalog contains all **421 statically registered non-model cases**, the loader and full-model cases, and the **11 expanded chain-node cases**. The node family becomes one `softmax` case for `ci_softmax_int8`, or N cases for another selected artifact. Case count is distinct from hardware builds and inference transactions.

<details><summary>controller.ConvChannelAddressSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. repeat input addresses for both filters and start the second output plane at 16](../src/test/scala/controller/ConvChannelAddressSpec.scala#L112) | 72 tap addresses/data/first/endGroup/last; 18 output channel/address/data writes at 0..8,16..24; done; mirror gaps untouched (mirror, not direct RAM gap reads). |

</details>

<details><summary>controller.LaneTraversalSpec — 16 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve addresses and lane-local boundaries for spaced rectangular overlap at P=1](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [2. preserve addresses and lane-local boundaries for large strides at P=1](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [3. preserve addresses and lane-local boundaries for empty assignments at P=1](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [4. preserve addresses and lane-local boundaries for entirely padded windows at P=1](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [5. preserve addresses and lane-local boundaries for spaced rectangular overlap at P=2](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [6. preserve addresses and lane-local boundaries for large strides at P=2](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [7. preserve addresses and lane-local boundaries for empty assignments at P=2](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [8. preserve addresses and lane-local boundaries for entirely padded windows at P=2](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [9. preserve addresses and lane-local boundaries for spaced rectangular overlap at P=4](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [10. preserve addresses and lane-local boundaries for large strides at P=4](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [11. preserve addresses and lane-local boundaries for empty assignments at P=4](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [12. preserve addresses and lane-local boundaries for entirely padded windows at P=4](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [13. preserve addresses and lane-local boundaries for spaced rectangular overlap at P=8](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [14. preserve addresses and lane-local boundaries for large strides at P=8](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [15. preserve addresses and lane-local boundaries for empty assignments at P=8](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |
| [16. preserve addresses and lane-local boundaries for entirely padded windows at P=8](../src/test/scala/controller/LaneTraversalSpec.scala#L26) | Every assigned lane address/enable/padding=-128/first/endGroup/lane-local last; idle lanes invalid; final inactivity; reset between runs. |

</details>

<details><summary>controller.LayerMemorySpec — 2 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve zero padding and metadata across convolution stalls](../src/test/scala/controller/LayerMemorySpec.scala#L80) | Exact zero-padded convolution tap stream and group/final flags, held data/valid, completion. |
| [2. use the 8-bit pooling minimum even with 32-bit memory storage](../src/test/scala/controller/LayerMemorySpec.scala#L94) | Exact pooling padding -128 despite 32-bit RAM; signed taps/group/final flags, held data/valid, completion. |

</details>

<details><summary>controller.PoolAddressSpec — 6 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve every request, stall and restart for overlapping rectangular windows and spaced channels](../src/test/scala/controller/PoolAddressSpec.scala#L21) | All request addresses/enables/minimum padding/metadata; start precedence over advance; live restart; active reset; two full sweeps; held final and idle requests. |
| [2. preserve every request, stall and restart for strides larger than the kernel](../src/test/scala/controller/PoolAddressSpec.scala#L21) | All request addresses/enables/minimum padding/metadata; start precedence over advance; live restart; active reset; two full sweeps; held final and idle requests. |
| [3. preserve every request, stall and restart for singleton dimensions and a stride equal to capacity](../src/test/scala/controller/PoolAddressSpec.scala#L21) | All request addresses/enables/minimum padding/metadata; start precedence over advance; live restart; active reset; two full sweeps; held final and idle requests. |
| [4. preserve every request, stall and restart for fully padded windows and negative intermediate addresses](../src/test/scala/controller/PoolAddressSpec.scala#L21) | All request addresses/enables/minimum padding/metadata; start precedence over advance; live restart; active reset; two full sweeps; held final and idle requests. |
| [5. preserve every request, stall and restart for MNIST pool1 geometry](../src/test/scala/controller/PoolAddressSpec.scala#L21) | All request addresses/enables/minimum padding/metadata; start precedence over advance; live restart; active reset; two full sweeps; held final and idle requests. |
| [6. preserve every request, stall and restart for MNIST pool2 geometry](../src/test/scala/controller/PoolAddressSpec.scala#L21) | All request addresses/enables/minimum padding/metadata; start precedence over advance; live restart; active reset; two full sweeps; held final and idle requests. |

</details>

<details><summary>controller.ReadLayoutSpec — 5 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. read both convolution input channels with the selected physical stride](../src/test/scala/controller/ReadLayoutSpec.scala#L16) | Two Conv channels at selected packed/spaced strides; exhausted invalid. |
| [2. read pooling channels using the stage-selected physical stride](../src/test/scala/controller/ReadLayoutSpec.scala#L32) | Pool channels at static stride16; exhausted invalid. |
| [3. skip gaps on repeated sequential reads and keep addresses stable during stalls](../src/test/scala/controller/ReadLayoutSpec.scala#L44) | Sequential packed/spaced two passes; stalled addresses and tensor last. |
| [4. use the planned channel stride without a runtime layout divider](../src/test/scala/controller/ReadLayoutSpec.scala#L62) | Static planned stride16 for three 9-element channels over two passes; last. Name does not assert absence of emitted divider. |
| [5. increment flattened non-power-of-two blocks through stalls, sweeps and restart](../src/test/scala/controller/ReadLayoutSpec.scala#L75) | Flattened 18 elements, 9/16 block layout, three sweeps; first/endGroup/last/address held for three clocks; reset/restart. |

</details>

<details><summary>controller.SharedWindowControlSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. load different geometries into the same counters and hold configuration during stalls](../src/test/scala/controller/SharedWindowControlSpec.scala#L12) | All addresses/padding/first/endGroup/last; ignore changed live configuration; held requests; independently stalled output addresses/last; both traversal/output terminate. |

</details>

<details><summary>controller.WindowControlSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. read every 3x3 window of an 8x8 memory in convolution order](../src/test/scala/controller/WindowControlSpec.scala#L41) | All 324 addresses/Vec data/metadata and no padding; initial stall; completion idle; new start address0. |

</details>

<details><summary>fpga.InputQuantizerSpec — 6 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. convert all 256 original ONNX input values with stable stalls for classifier 0](../src/test/scala/fpga/InputQuantizerSpec.scala#L34) | Each classifier LUT covers all 256 bytes twice, stalls0..3, bubbles, mid-sequence reset; exact unsigned encoded LUT output/valid/ready. |
| [2. convert all 256 original ONNX input values with stable stalls for classifier 1](../src/test/scala/fpga/InputQuantizerSpec.scala#L34) | Each classifier LUT covers all 256 bytes twice, stalls0..3, bubbles, mid-sequence reset; exact unsigned encoded LUT output/valid/ready. |
| [3. convert all 256 original ONNX input values with stable stalls for classifier 2](../src/test/scala/fpga/InputQuantizerSpec.scala#L34) | Each classifier LUT covers all 256 bytes twice, stalls0..3, bubbles, mid-sequence reset; exact unsigned encoded LUT output/valid/ready. |
| [4. match the integer model reference and prequantized tensor after reset/repeated raw requests P=1](../src/test/scala/fpga/InputQuantizerSpec.scala#L79) | Prequantized tensor boundary bytes all 784 plus integer model output/masks/last; reset after 117 raw inputs; two requests, one bubbled; inference valid and equal cycles independent of input stalls. Only FIRST classifier receives full hardware inference unless optional local raw sample supplied. |
| [5. match the integer model reference and prequantized tensor after reset/repeated raw requests P=2](../src/test/scala/fpga/InputQuantizerSpec.scala#L79) | Prequantized tensor boundary bytes all 784 plus integer model output/masks/last; reset after 117 raw inputs; two requests, one bubbled; inference valid and equal cycles independent of input stalls. Only FIRST classifier receives full hardware inference unless optional local raw sample supplied. |
| [6. match the integer model reference and prequantized tensor after reset/repeated raw requests P=4](../src/test/scala/fpga/InputQuantizerSpec.scala#L79) | Prequantized tensor boundary bytes all 784 plus integer model output/masks/last; reset after 117 raw inputs; two requests, one bubbled; inference valid and equal cycles independent of input stalls. Only FIRST classifier receives full hardware inference unless optional local raw sample supplied. |

</details>

<details><summary>fpga.TensorUartBridgeSpec — 15 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. accept two 784-byte requests and emit ten tensor bytes followed by eight cycle bytes at P=1](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L106) | Two784-byte requests/10-byte outputs+8 little-endian cycle bytes; only final complete request last; packed lane ordering and no partial launch; no early/extra TX; next request immediately after final stop. |
| [2. accept two 784-byte requests and emit ten tensor bytes followed by eight cycle bytes at P=2](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L106) | Two784-byte requests/10-byte outputs+8 little-endian cycle bytes; only final complete request last; packed lane ordering and no partial launch; no early/extra TX; next request immediately after final stop. |
| [3. accept two 784-byte requests and emit ten tensor bytes followed by eight cycle bytes at P=4](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L106) | Two784-byte requests/10-byte outputs+8 little-endian cycle bytes; only final complete request last; packed lane ordering and no partial launch; no early/extra TX; next request immediately after final stop. |
| [4. quantize raw UART bytes before packing, recover reset and retain metadata at P=1](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L131) | 257 raw bytes through deterministic LUT, partial final input at P=2/4; reset partial request, two full requests; quantized input bytes and metadata association. |
| [5. quantize raw UART bytes before packing, recover reset and retain metadata at P=2](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L131) | 257 raw bytes through deterministic LUT, partial final input at P=2/4; reset partial request, two full requests; quantized input bytes and metadata association. |
| [6. quantize raw UART bytes before packing, recover reset and retain metadata at P=4](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L131) | 257 raw bytes through deterministic LUT, partial final input at P=2/4; reset partial request, two full requests; quantized input bytes and metadata association. |
| [7. hold full and partial input packets under stalls and serialize a partial final output packet](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L152) | 5 input/6 output/P4 with blocked consumer: full4 + partial1 held; output partial2 serialized; exact signed bytes. |
| [8. latch framing and overrun faults and recover complete transactions after reset](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L164) | Framing and overrun fault latch, hold until reset; subsequent complete correct request/response. |
| [9. fault on unsolicited input while computing and cancel a partial request on reset](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L180) | Reset partial input; reject unsolicited input during compute; reset→fresh complete request. |
| [10. reject empty, noncontiguous, short and incorrectly terminated model outputs](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L195) | FIVE builds masks0,5,3,15,7 with bad last combinations for output length 3/P4; fault latch and idle TX. |
| [11. cancel an active response on reset and accept a complete replacement request](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L210) | Reset active zero TX byte; idle recovery and full replacement transaction. |
| [12. serialize 784 output bytes before metadata without buffering the tensor](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L223) | 784-byte output streamed then8 metadata, no extra byte; length/serialization exercised (buffering architecture not structurally asserted). |
| [13. cancel metadata in flight on reset and keep the next response associated](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L232) | Reset during cycle metadata TX; next request gets its own complete metadata. |
| [14. hold the captured metadata while TX is busy even if the upstream status changes](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L244) | Captured64-bit metadata remains fixed after upstream valid/data changes during TX. |
| [15. require a valid measurement rather than transmitting invented metadata](../src/test/scala/fpga/TensorUartBridgeSpec.scala#L255) | Invalid measurement faults instead of fabricated metadata; reset and next correct measurement transaction. |

</details>

<details><summary>fpga.UartSpec — 6 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. receive signed-bit patterns at 50000000 Hz / 115200 baud](../src/test/scala/fpga/UartSpec.scala#L14) | RX six signed-bit patterns, data/valid/framing/overrun, consumption empties slot. |
| [2. receive signed-bit patterns at 100000000 Hz / 115200 baud](../src/test/scala/fpga/UartSpec.scala#L14) | RX six signed-bit patterns, data/valid/framing/overrun, consumption empties slot. |
| [3. hold every TX bit for 868 clocks and finish only after the full stop bit](../src/test/scala/fpga/UartSpec.scala#L40) | TX four bytes, every bit 868 clocks incl stop; ready/busy/done exact; consecutive valid; reset mid-frame idle and no delayed done. |
| [4. reject a short start and retain the two-stage RX sampling latency through reset](../src/test/scala/fpga/UartSpec.scala#L76) | Short start rejected; RX reset mid-frame; exact two-stage sample visibility; held data. |
| [5. pulse framing and overrun errors, preserve stalled data, and refill on consumption](../src/test/scala/fpga/UartSpec.scala#L105) | Framing/overrun each pulse once; stalled byte retained; simultaneous consumption/new stop sampling refills; reset errors/data clear. |
| [6. reject unsupported divisors rather than silently changing baud timing](../src/test/scala/fpga/UartSpec.scala#L144) | Host timing validation rejects zero/unsupported divisors; no hardware generated. |

</details>

<details><summary>generator.BankedReadDispatcherSpec — 10 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. hold a stalled lane without blocking other lanes or changing accepted metadata at P=1](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L46) | Lane0 held70 clocks, others independent; exact data/metadata even while stalled; credits≤4 and saturation; simultaneous metadata retire/refill occurs; all accepted/consumed counts and busy drains. |
| [2. hold a stalled lane without blocking other lanes or changing accepted metadata at P=2](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L46) | Lane0 held70 clocks, others independent; exact data/metadata even while stalled; credits≤4 and saturation; simultaneous metadata retire/refill occurs; all accepted/consumed counts and busy drains. |
| [3. hold a stalled lane without blocking other lanes or changing accepted metadata at P=4](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L46) | Lane0 held70 clocks, others independent; exact data/metadata even while stalled; credits≤4 and saturation; simultaneous metadata retire/refill occurs; all accepted/consumed counts and busy drains. |
| [4. hold a stalled lane without blocking other lanes or changing accepted metadata at P=8](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L46) | Lane0 held70 clocks, others independent; exact data/metadata even while stalled; credits≤4 and saturation; simultaneous metadata retire/refill occurs; all accepted/consumed counts and busy drains. |
| [5. isolate request reservation from fabric ready and cancel queued work on reset at P=2](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L128) | Two-entry request reservation decoupled from combinational fabric ready; full-queue registered recovery, simultaneous dequeue/enqueue; reset cancels queued/in-flight work; one clean replacement. |
| [6. isolate request reservation from fabric ready and cancel queued work on reset at P=4](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L128) | Two-entry request reservation decoupled from combinational fabric ready; full-queue registered recovery, simultaneous dequeue/enqueue; reset cancels queued/in-flight work; one clean replacement. |
| [7. isolate request reservation from fabric ready and cancel queued work on reset at P=8](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L128) | Two-entry request reservation decoupled from combinational fabric ready; full-queue registered recovery, simultaneous dequeue/enqueue; reset cancels queued/in-flight work; one clean replacement. |
| [8. broadcast one physical read into independently stalled scalar operand queues at P=2](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L187) | Real RAM broadcast(-23) into per-lane queues; lane0 held60 clocks, lane1 drains9; exact first/last and all counts; physical reads<9P; busy drains. |
| [9. broadcast one physical read into independently stalled scalar operand queues at P=4](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L187) | Real RAM broadcast(-23) into per-lane queues; lane0 held60 clocks, lane1 drains9; exact first/last and all counts; physical reads<9P; busy drains. |
| [10. broadcast one physical read into independently stalled scalar operand queues at P=8](../src/test/scala/generator/BankedReadDispatcherSpec.scala#L187) | Real RAM broadcast(-23) into per-lane queues; lane0 held60 clocks, lane1 drains9; exact first/last and all counts; physical reads<9P; busy drains. |

</details>

<details><summary>generator.DirectMemoryReadSpec — 2 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. return data one clock after acceptance and sustain one value per clock](../src/test/scala/generator/DirectMemoryReadSpec.scala#L66) | One-cycle accepted response and one per cycle, exact metadata/address, no requests/output after drain. |
| [2. hold first middle and final responses during stalls and restart cleanly](../src/test/scala/generator/DirectMemoryReadSpec.scala#L86) | First/middle/final responses held four cycles with no new acceptance; exact metadata; two clear/reload runs. |

</details>

<details><summary>generator.SchedulingPlanSpec — 10 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. describe complete lane assignments and distinguish enqueue from commit](../src/test/scala/generator/SchedulingPlanSpec.scala#L9) | Complete logical lane partition and lane-last counts; commit/drain/activation/parameter outstanding each block completion; illegal counts rejected. |
| [2. group the supplied MNIST operator layouts without constructing hardware](../src/test/scala/generator/SchedulingPlanSpec.scala#L36) | Synthetic MNIST exact grouped stage types, every node retained, stored one-node stages, storage8 vs32, input/output shapes. |
| [3. group arbitrary element-wise sequences and retain ordered quantization transitions](../src/test/scala/generator/SchedulingPlanSpec.scala#L65) | Ordered element-wise/Requantize widths8→16→8; grouped vs stored count. |
| [4. start a stage at every memory-backed input including Softmax's repeated passes](../src/test/scala/generator/SchedulingPlanSpec.scala#L80) | New stage per memory head; two multidimensional Softmax axes; three passes planned. |
| [5. chain across packed Flatten and Reshape while retaining stored comparison stages](../src/test/scala/generator/SchedulingPlanSpec.scala#L94) | Packed Flatten/Reshape chain grouping, view-disabled barriers, empty group. |
| [6. eliminate consecutive packed input and output views without a stored stage](../src/test/scala/generator/SchedulingPlanSpec.scala#L106) | Consecutive view-only graph eliminates all stages; prefix aliases adjust next traversal. |
| [7. retain original physical blocks across flattened aliases and decide window fallback statically](../src/test/scala/generator/SchedulingPlanSpec.scala#L117) | ChannelSpaced(9,16) retained across compatible views; crossing view compacts statically and uses packed downstream stage. |
| [8. reject a stream tail that reads a different tensor or changes shape](../src/test/scala/generator/SchedulingPlanSpec.scala#L142) | Reject different stream tensor or changed stage-tail shape. |
| [9. plan the supplied tiny convolution without constructing hardware](../src/test/scala/generator/SchedulingPlanSpec.scala#L152) | Tiny Conv shapes and four taps. |
| [10. plan a pooling stage without constructing a convolution traversal](../src/test/scala/generator/SchedulingPlanSpec.scala#L159) | PoolWindow chosen, channel/taps/bit-width/output layout. |

</details>

<details><summary>generator.MemoryHandlerSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. route all operations, swap only on final writes and reuse both memories](../src/test/scala/generator/MemoryHandlerSpec.scala#L10) | All shared routes; consecutive response cadence and values/first/last; write completed only final packet; source swaps exactly then, sourceFull; reread B/A, resetTensor reinitializes ownership. |

</details>

<details><summary>generator.ModelReferenceTest — N cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. match the reference for conv](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [2. match the reference for conv/ReLU](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [3. match the reference for conv/Requantize](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [4. match the reference for pool](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [5. match the reference for flat](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [6. match the reference for transition_quantize](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [7. match the reference for reshape](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [8. match the reference for linear](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [9. match the reference for linear/Requantize](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [10. match the reference for tanh](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |
| [11. match the reference for softmax](../src/test/scala/generator/ModelReferenceTest.scala#L26) | Predecode exact HEX lengths; numerical equality for EVERY element, packed masks/last; repeated vectors in SAME DUT build. P1 memory nodes no extras/ready. Node references ALWAYS INTEGER even when referenceSource=onnx; per-node cycle values logged, not baselined. |

</details>

<details><summary>generator.SharedConvSpec — 3 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. elaborate exactly one physical WindowControl for two convolution layers](../src/test/scala/generator/SharedConvSpec.scala#L15) | CHIRRTL exactly one WindowControl, one MemoryHandler, two TensorMemory; no simulator. |
| [2. load two different layer configurations and finish each stored result before switching](../src/test/scala/generator/SharedConvSpec.scala#L31) | Exact two-layer stride/pad/bias/saturation output; masks/last and ready/restart; internal config/commit ordering exercised indirectly. |
| [3. store the 4x4 one-to-two-channel result with spacing 16 and drain both channels](../src/test/scala/generator/SharedConvSpec.scala#L60) | Capacity32; exact two-filter spaced final drain and two runs; actual internal addresses not probed here. |

</details>

<details><summary>generator.StoredConvSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. finish the convolution memory before running requantization](../src/test/scala/generator/StoredConvSpec.scala#L13) | Plan two stages/32-bit intermediate; exact independent fixed-point quantized output and masks/last; readiness for repeated input. Final correctness exercises but does not explicitly observe physical switch barrier. |

</details>

<details><summary>memory.BankedActivationMemorySpec — 49 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve capacity, mapping, conflicts, broadcast and FIFO delivery at P=1 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L254) | 80 mixed conflict-free/conflicting/broadcast/random requests; partial/inactive/padded lanes; FIFO tags/data while held; physical read count; slot saturation; contiguous/same-bank issue-cycle assertions; younger-bank bypass only single-port. |
| [2. preserve capacity, mapping, conflicts, broadcast and FIFO delivery at P=2 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L254) | 80 mixed conflict-free/conflicting/broadcast/random requests; partial/inactive/padded lanes; FIFO tags/data while held; physical read count; slot saturation; contiguous/same-bank issue-cycle assertions; younger-bank bypass only single-port. |
| [3. preserve capacity, mapping, conflicts, broadcast and FIFO delivery at P=4 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L254) | 80 mixed conflict-free/conflicting/broadcast/random requests; partial/inactive/padded lanes; FIFO tags/data while held; physical read count; slot saturation; contiguous/same-bank issue-cycle assertions; younger-bank bypass only single-port. |
| [4. preserve capacity, mapping, conflicts, broadcast and FIFO delivery at P=8 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L254) | 80 mixed conflict-free/conflicting/broadcast/random requests; partial/inactive/padded lanes; FIFO tags/data while held; physical read count; slot saturation; contiguous/same-bank issue-cycle assertions; younger-bank bypass only single-port. |
| [5. preserve capacity, mapping, conflicts, broadcast and FIFO delivery at P=2 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L254) | 80 mixed conflict-free/conflicting/broadcast/random requests; partial/inactive/padded lanes; FIFO tags/data while held; physical read count; slot saturation; contiguous/same-bank issue-cycle assertions; younger-bank bypass only single-port. |
| [6. preserve capacity, mapping, conflicts, broadcast and FIFO delivery at P=8 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L254) | 80 mixed conflict-free/conflicting/broadcast/random requests; partial/inactive/padded lanes; FIFO tags/data while held; physical read count; slot saturation; contiguous/same-bank issue-cycle assertions; younger-bank bypass only single-port. |
| [7. track real write commits and fence whole-buffer ownership at P=1 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L307) | Physical commit increments vs enqueue; all writes exactly once; source remains unchanged until final writes AND held reads retire; two ownership switches and readback. |
| [8. track real write commits and fence whole-buffer ownership at P=2 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L307) | Physical commit increments vs enqueue; all writes exactly once; source remains unchanged until final writes AND held reads retire; two ownership switches and readback. |
| [9. track real write commits and fence whole-buffer ownership at P=4 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L307) | Physical commit increments vs enqueue; all writes exactly once; source remains unchanged until final writes AND held reads retire; two ownership switches and readback. |
| [10. track real write commits and fence whole-buffer ownership at P=8 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L307) | Physical commit increments vs enqueue; all writes exactly once; source remains unchanged until final writes AND held reads retire; two ownership switches and readback. |
| [11. track real write commits and fence whole-buffer ownership at P=2 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L307) | Physical commit increments vs enqueue; all writes exactly once; source remains unchanged until final writes AND held reads retire; two ownership switches and readback. |
| [12. track real write commits and fence whole-buffer ownership at P=8 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L307) | Physical commit increments vs enqueue; all writes exactly once; source remains unchanged until final writes AND held reads retire; two ownership switches and readback. |
| [13. retain channel-spaced addresses and cancel queues on reset/restart at P=1 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L342) | Spaced 0..8/16..24 readback; reset and restart with queued reads/writes; source/count/queue/completion canceled and five clocks without ghosts. |
| [14. retain channel-spaced addresses and cancel queues on reset/restart at P=2 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L342) | Spaced 0..8/16..24 readback; reset and restart with queued reads/writes; source/count/queue/completion canceled and five clocks without ghosts. |
| [15. retain channel-spaced addresses and cancel queues on reset/restart at P=4 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L342) | Spaced 0..8/16..24 readback; reset and restart with queued reads/writes; source/count/queue/completion canceled and five clocks without ghosts. |
| [16. retain channel-spaced addresses and cancel queues on reset/restart at P=8 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L342) | Spaced 0..8/16..24 readback; reset and restart with queued reads/writes; source/count/queue/completion canceled and five clocks without ghosts. |
| [17. retain channel-spaced addresses and cancel queues on reset/restart at P=2 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L342) | Spaced 0..8/16..24 readback; reset and restart with queued reads/writes; source/count/queue/completion canceled and five clocks without ghosts. |
| [18. retain channel-spaced addresses and cancel queues on reset/restart at P=8 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L342) | Spaced 0..8/16..24 readback; reset and restart with queued reads/writes; source/count/queue/completion canceled and five clocks without ghosts. |
| [19. handle capacity smaller than P with inaccessible empty partitions at P=1 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L374) | Capacity1, empty partitions, seven broadcasts and stalled FIFO response; exact commits/read counts. |
| [20. handle capacity smaller than P with inaccessible empty partitions at P=2 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L374) | Capacity1, empty partitions, seven broadcasts and stalled FIFO response; exact commits/read counts. |
| [21. handle capacity smaller than P with inaccessible empty partitions at P=4 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L374) | Capacity1, empty partitions, seven broadcasts and stalled FIFO response; exact commits/read counts. |
| [22. handle capacity smaller than P with inaccessible empty partitions at P=8 dual=false](../src/test/scala/memory/BankedActivationMemorySpec.scala#L374) | Capacity1, empty partitions, seven broadcasts and stalled FIFO response; exact commits/read counts. |
| [23. handle capacity smaller than P with inaccessible empty partitions at P=2 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L374) | Capacity1, empty partitions, seven broadcasts and stalled FIFO response; exact commits/read counts. |
| [24. handle capacity smaller than P with inaccessible empty partitions at P=8 dual=true](../src/test/scala/memory/BankedActivationMemorySpec.scala#L374) | Capacity1, empty partitions, seven broadcasts and stalled FIFO response; exact commits/read counts. |
| [25. emit P shared dual-port banks across both buffers at P=2](../src/test/scala/memory/BankedActivationMemorySpec.scala#L385) | CHIRRTL counts P shared DualPortRAM instances across two buffers; P=1 dual rejected; verification bitmap absent. No native compile. |
| [26. emit P shared dual-port banks across both buffers at P=4](../src/test/scala/memory/BankedActivationMemorySpec.scala#L385) | CHIRRTL counts P shared DualPortRAM instances across two buffers; P=1 dual rejected; verification bitmap absent. No native compile. |
| [27. emit P shared dual-port banks across both buffers at P=8](../src/test/scala/memory/BankedActivationMemorySpec.scala#L385) | CHIRRTL counts P shared DualPortRAM instances across two buffers; P=1 dual rejected; verification bitmap absent. No native compile. |
| [28. emit exactly 2P bank instances and no runtime banking dividers for P=1/2/4/8/16](../src/test/scala/memory/BankedActivationMemorySpec.scala#L400) | CHIRRTL and SV at P=1/2/4/8/16: 2P instances, total rows=34, balanced partitions, no div/rem, no TensorMemory/verification bitmap; reject invalid P. No native compile. |
| [29. preserve one-cycle physical bank read latency](../src/test/scala/memory/BankedActivationMemorySpec.scala#L428) | ActivationBank signed minimum read and readValid exactly one edge later; disabled valid clears. |
| [30. adapt a buffered P=1 response to the legacy one-cycle acceptance contract](../src/test/scala/memory/BankedActivationMemorySpec.scala#L439) | P=1 adapter returns accepted response one cycle after delayed ready; disabled address yields zero; release forwarded. |
| [31. reject invalid read transactions at P=1](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [32. reject invalid write transactions at P=1](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [33. reject invalid duplicate transactions at P=1](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [34. reject invalid length transactions at P=1](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [35. reject invalid read transactions at P=2](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [36. reject invalid write transactions at P=2](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [37. reject invalid duplicate transactions at P=2](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [38. reject invalid length transactions at P=2](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [39. reject invalid duplicate-packet transactions at P=2](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [40. reject invalid read transactions at P=4](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [41. reject invalid write transactions at P=4](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [42. reject invalid duplicate transactions at P=4](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [43. reject invalid length transactions at P=4](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [44. reject invalid duplicate-packet transactions at P=4](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [45. reject invalid read transactions at P=8](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [46. reject invalid write transactions at P=8](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [47. reject invalid duplicate transactions at P=8](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [48. reject invalid length transactions at P=8](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |
| [49. reject invalid duplicate-packet transactions at P=8](../src/test/scala/memory/BankedActivationMemorySpec.scala#L479) | Expected ChiselAssertionError for out-of-range read/write, cross-packet duplicate, length 18>17, same-packet duplicate; duplicate-packet only P>1. No dual-mode negative cases. |

</details>

<details><summary>memory.ParameterMemorySpec — 6 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. retain one-cycle reads and disabled output at 1 x 8 across depth boundaries](../src/test/scala/memory/ParameterMemorySpec.scala#L39) | Host partitions ≤4096 reconstruct every original word; hardware old output before edge, exact value after one edge, disabled output hold; both sides of EVERY 4K boundary, reverse reads, partial bank, 32K/64K high-bit aliasing. |
| [2. retain one-cycle reads and disabled output at 912 x 32 across depth boundaries](../src/test/scala/memory/ParameterMemorySpec.scala#L39) | Host partitions ≤4096 reconstruct every original word; hardware old output before edge, exact value after one edge, disabled output hold; both sides of EVERY 4K boundary, reverse reads, partial bank, 32K/64K high-bit aliasing. |
| [3. retain one-cycle reads and disabled output at 4097 x 8 across depth boundaries](../src/test/scala/memory/ParameterMemorySpec.scala#L39) | Host partitions ≤4096 reconstruct every original word; hardware old output before edge, exact value after one edge, disabled output hold; both sides of EVERY 4K boundary, reverse reads, partial bank, 32K/64K high-bit aliasing. |
| [4. retain one-cycle reads and disabled output at 65537 x 8 across depth boundaries](../src/test/scala/memory/ParameterMemorySpec.scala#L39) | Host partitions ≤4096 reconstruct every original word; hardware old output before edge, exact value after one edge, disabled output hold; both sides of EVERY 4K boundary, reverse reads, partial bank, 32K/64K high-bit aliasing. |
| [5. retain one-cycle reads and disabled output at 466944 x 8 across depth boundaries](../src/test/scala/memory/ParameterMemorySpec.scala#L39) | Host partitions ≤4096 reconstruct every original word; hardware old output before edge, exact value after one edge, disabled output hold; both sides of EVERY 4K boundary, reverse reads, partial bank, 32K/64K high-bit aliasing. |
| [6. retain one-cycle reads and disabled output at 715008 x 8 across depth boundaries](../src/test/scala/memory/ParameterMemorySpec.scala#L39) | Host partitions ≤4096 reconstruct every original word; hardware old output before edge, exact value after one edge, disabled output hold; both sides of EVERY 4K boundary, reverse reads, partial bank, 32K/64K high-bit aliasing. |

</details>

<details><summary>memory.TensorMemoryTest — 3 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. fill before reading, return signed data in one cycle and reuse storage](../src/test/scala/memory/TensorMemoryTest.scala#L41) | Fill-only writes and read exclusion until full; every signed read one edge later; disabled read zero; response pulse; two release/reuse runs. |
| [2. store controller-supplied physical addresses and clear for a new tensor](../src/test/scala/memory/TensorMemoryTest.scala#L75) | 18 writes at 0..8,16..24; idle count; readback; clear gates read/write and resets count/full. |
| [3. preserve an accepted response while clearing the completed tensor](../src/test/scala/memory/TensorMemoryTest.scala#L107) | Accepted response survives clear edge; next response invalid and count/full reset. |

</details>

<details><summary>model.MemoryHandlerOperatorsSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. route repeated linear reductions and multi-pass softmax through the same handler](../src/test/scala/generator/MemoryHandlerOperatorsSpec.scala#L15) | Raw Linear signed outputs; or Linear→Requantize→Softmax→ReLU→Requantize gives32,32; exact output masks/last via helper; shared grouped stage count; P1 ready on restart. Equal logits only in Softmax integration. |

</details>

<details><summary>model.ModelLoaderTest — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. load and print the imported model data](../src/test/scala/model/ModelLoaderTest.scala#L18) | Nonempty nodes and loaded parameter length=shape.product (asserted twice); prints remaining metadata, does not assert it. No negative loader tests. |

</details>

<details><summary>model.ParallelConvSpec — 46 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. reconstruct uneven channel banks with invariant logical capacity](../src/test/scala/generator/ParallelConvSpec.scala#L82) | Host reconstruct uneven channel weight/bias banks, invariant exact capacity for P=1/2/4/8,OC1/3/5/9,taps 1/3/18. |
| [2. preserve exact reductions, wrapping, tails and repeated models case=0 P=1](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [3. preserve exact reductions, wrapping, tails and repeated models case=1 P=1](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [4. preserve exact reductions, wrapping, tails and repeated models case=2 P=1](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [5. preserve exact reductions, wrapping, tails and repeated models case=3 P=1](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [6. preserve exact reductions, wrapping, tails and repeated models case=4 P=1](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [7. preserve exact reductions, wrapping, tails and repeated models case=5 P=1](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [8. preserve exact reductions, wrapping, tails and repeated models case=6 P=1](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [9. preserve exact reductions, wrapping, tails and repeated models case=0 P=2](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [10. preserve exact reductions, wrapping, tails and repeated models case=1 P=2](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [11. preserve exact reductions, wrapping, tails and repeated models case=2 P=2](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [12. preserve exact reductions, wrapping, tails and repeated models case=3 P=2](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [13. preserve exact reductions, wrapping, tails and repeated models case=4 P=2](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [14. preserve exact reductions, wrapping, tails and repeated models case=5 P=2](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [15. preserve exact reductions, wrapping, tails and repeated models case=6 P=2](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [16. preserve exact reductions, wrapping, tails and repeated models case=0 P=4](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [17. preserve exact reductions, wrapping, tails and repeated models case=1 P=4](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [18. preserve exact reductions, wrapping, tails and repeated models case=2 P=4](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [19. preserve exact reductions, wrapping, tails and repeated models case=3 P=4](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [20. preserve exact reductions, wrapping, tails and repeated models case=4 P=4](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [21. preserve exact reductions, wrapping, tails and repeated models case=5 P=4](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [22. preserve exact reductions, wrapping, tails and repeated models case=6 P=4](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [23. preserve exact reductions, wrapping, tails and repeated models case=0 P=8](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [24. preserve exact reductions, wrapping, tails and repeated models case=1 P=8](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [25. preserve exact reductions, wrapping, tails and repeated models case=2 P=8](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [26. preserve exact reductions, wrapping, tails and repeated models case=3 P=8](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [27. preserve exact reductions, wrapping, tails and repeated models case=4 P=8](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [28. preserve exact reductions, wrapping, tails and repeated models case=5 P=8](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [29. preserve exact reductions, wrapping, tails and repeated models case=6 P=8](../src/test/scala/generator/ParallelConvSpec.scala#L94) | C0..C6 × P=1/2/4/8; two complementary signed inputs; exact wrapped then ReLU/quantized outputs/masks/last; padded/overlap/stride/empty lane/uneven channel geometry. Arithmetic can be hidden by tail saturation. |
| [30. retain separately stored Conv tails and restart P=2](../src/test/scala/generator/ParallelConvSpec.scala#L110) | C=(2,3,5,7,K2,s2,p0), chaining=false; two exact repeated models/masks/last. |
| [31. retain separately stored Conv tails and restart P=4](../src/test/scala/generator/ParallelConvSpec.scala#L110) | C=(2,3,5,7,K2,s2,p0), chaining=false; two exact repeated models/masks/last. |
| [32. retain separately stored Conv tails and restart P=8](../src/test/scala/generator/ParallelConvSpec.scala#L110) | C=(2,3,5,7,K2,s2,p0), chaining=false; two exact repeated models/masks/last. |
| [33. broadcast parameters and arbitrate divergent taps with independent scalar stalls P=2](../src/test/scala/generator/ParallelConvSpec.scala#L122) | LEGACY ConvParameterDelivery+Conv cores: per-lane independent windows/stalls, lane0 held100; raw outputs/last and progress; broadcasts>0/waits>0 and reads+broadcasts=logical taps; reset gates live grants/traffic. Bypassed by current banked Conv executor. |
| [34. broadcast parameters and arbitrate divergent taps with independent scalar stalls P=4](../src/test/scala/generator/ParallelConvSpec.scala#L122) | LEGACY ConvParameterDelivery+Conv cores: per-lane independent windows/stalls, lane0 held100; raw outputs/last and progress; broadcasts>0/waits>0 and reads+broadcasts=logical taps; reset gates live grants/traffic. Bypassed by current banked Conv executor. |
| [35. broadcast parameters and arbitrate divergent taps with independent scalar stalls P=8](../src/test/scala/generator/ParallelConvSpec.scala#L122) | LEGACY ConvParameterDelivery+Conv cores: per-lane independent windows/stalls, lane0 held100; raw outputs/last and progress; broadcasts>0/waits>0 and reads+broadcasts=logical taps; reset gates live grants/traffic. Bypassed by current banked Conv executor. |
| [36. align delayed spaced activation responses, held writes and reset cancellation P=2 pad=0](../src/test/scala/generator/ParallelConvSpec.scala#L197) | Current buffered raw stage: IC3 OC5 H3 W5 K2 stride1, pad0/1, spaced15/21; delayed responses and blocked writes; abort at 40/200 then two complete runs; no repeated physical input read, all inputs loaded once, local padding no reads, unique output destinations/raw values/last, stable write packet, drained. |
| [37. align delayed spaced activation responses, held writes and reset cancellation P=2 pad=1](../src/test/scala/generator/ParallelConvSpec.scala#L197) | Current buffered raw stage: IC3 OC5 H3 W5 K2 stride1, pad0/1, spaced15/21; delayed responses and blocked writes; abort at 40/200 then two complete runs; no repeated physical input read, all inputs loaded once, local padding no reads, unique output destinations/raw values/last, stable write packet, drained. |
| [38. align delayed spaced activation responses, held writes and reset cancellation P=4 pad=0](../src/test/scala/generator/ParallelConvSpec.scala#L197) | Current buffered raw stage: IC3 OC5 H3 W5 K2 stride1, pad0/1, spaced15/21; delayed responses and blocked writes; abort at 40/200 then two complete runs; no repeated physical input read, all inputs loaded once, local padding no reads, unique output destinations/raw values/last, stable write packet, drained. |
| [39. align delayed spaced activation responses, held writes and reset cancellation P=4 pad=1](../src/test/scala/generator/ParallelConvSpec.scala#L197) | Current buffered raw stage: IC3 OC5 H3 W5 K2 stride1, pad0/1, spaced15/21; delayed responses and blocked writes; abort at 40/200 then two complete runs; no repeated physical input read, all inputs loaded once, local padding no reads, unique output destinations/raw values/last, stable write packet, drained. |
| [40. align delayed spaced activation responses, held writes and reset cancellation P=8 pad=0](../src/test/scala/generator/ParallelConvSpec.scala#L197) | Current buffered raw stage: IC3 OC5 H3 W5 K2 stride1, pad0/1, spaced15/21; delayed responses and blocked writes; abort at 40/200 then two complete runs; no repeated physical input read, all inputs loaded once, local padding no reads, unique output destinations/raw values/last, stable write packet, drained. |
| [41. align delayed spaced activation responses, held writes and reset cancellation P=8 pad=1](../src/test/scala/generator/ParallelConvSpec.scala#L197) | Current buffered raw stage: IC3 OC5 H3 W5 K2 stride1, pad0/1, spaced15/21; delayed responses and blocked writes; abort at 40/200 then two complete runs; no repeated physical input read, all inputs loaded once, local padding no reads, unique output destinations/raw values/last, stable write packet, drained. |
| [42. measure Conv-heavy chained execution P=1](../src/test/scala/generator/ParallelConvSpec.scala#L275) | IC3 OC8 H9 W11 K3 pad1 twice; exact final results/masks/last, stage>0; cycle values logged, no baseline/speedup assertion. |
| [43. measure Conv-heavy chained execution P=2](../src/test/scala/generator/ParallelConvSpec.scala#L275) | IC3 OC8 H9 W11 K3 pad1 twice; exact final results/masks/last, stage>0; cycle values logged, no baseline/speedup assertion. |
| [44. measure Conv-heavy chained execution P=4](../src/test/scala/generator/ParallelConvSpec.scala#L275) | IC3 OC8 H9 W11 K3 pad1 twice; exact final results/masks/last, stage>0; cycle values logged, no baseline/speedup assertion. |
| [45. measure Conv-heavy chained execution P=8](../src/test/scala/generator/ParallelConvSpec.scala#L275) | IC3 OC8 H9 W11 K3 pad1 twice; exact final results/masks/last, stage>0; cycle values logged, no baseline/speedup assertion. |
| [46. elaborate P scalar cores and unique parameter capacity with scalar and dual-port activation banks](../src/test/scala/generator/ParallelConvSpec.scala#L310) | 18 CHIRRTL variants P=2/4/8 × OC1/3/9 × dualF/T: P Conv and no StoredConv,2P scalar orP dual RAMs,2min(P,OC) ROMs, unique parameter rows, no div/rem. No simulation. |

</details>

<details><summary>model.ParallelExecutionSpec — 32 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve scalar chains and assigned windows with stalls=false and repeated models at P=1 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [2. preserve scalar chains and assigned windows with stalls=true and repeated models at P=1 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [3. preserve scalar chains and assigned windows with stalls=false and repeated models at P=1 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [4. preserve scalar chains and assigned windows with stalls=true and repeated models at P=1 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [5. preserve scalar chains and assigned windows with stalls=false and repeated models at P=2 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [6. preserve scalar chains and assigned windows with stalls=true and repeated models at P=2 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [7. preserve scalar chains and assigned windows with stalls=false and repeated models at P=2 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [8. preserve scalar chains and assigned windows with stalls=true and repeated models at P=2 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [9. preserve scalar chains and assigned windows with stalls=false and repeated models at P=4 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [10. preserve scalar chains and assigned windows with stalls=true and repeated models at P=4 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [11. preserve scalar chains and assigned windows with stalls=false and repeated models at P=4 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [12. preserve scalar chains and assigned windows with stalls=true and repeated models at P=4 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [13. preserve scalar chains and assigned windows with stalls=false and repeated models at P=8 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [14. preserve scalar chains and assigned windows with stalls=true and repeated models at P=8 pool=false](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [15. preserve scalar chains and assigned windows with stalls=false and repeated models at P=8 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [16. preserve scalar chains and assigned windows with stalls=true and repeated models at P=8 pool=true](../src/test/scala/generator/ParallelExecutionSpec.scala#L131) | Exact stage starts/finishes, banked drained/enqueued=committed=expected at finish, write/lane-output totals; every output data/mask/last and held valid/payload; done; two full transactions. |
| [17. avoid injecting operands into empty lane assignments](../src/test/scala/generator/ParallelExecutionSpec.scala#L142) | Singleton/P4 output exact and aggregate lane/write counts; does not explicitly assert each unassigned laneInput=0. |
| [18. hold addressed results while the banked write interface is saturated at P=1](../src/test/scala/generator/ParallelExecutionSpec.scala#L153) | 257-element stage with variable reply delay and write-ready held until 90 then periodic; exact unique destinations/data/last, held packet incl masks/addresses, drained, empty replies, >50 write stalls. |
| [19. hold addressed results while the banked write interface is saturated at P=2](../src/test/scala/generator/ParallelExecutionSpec.scala#L153) | 257-element stage with variable reply delay and write-ready held until 90 then periodic; exact unique destinations/data/last, held packet incl masks/addresses, drained, empty replies, >50 write stalls. |
| [20. hold addressed results while the banked write interface is saturated at P=4](../src/test/scala/generator/ParallelExecutionSpec.scala#L153) | 257-element stage with variable reply delay and write-ready held until 90 then periodic; exact unique destinations/data/last, held packet incl masks/addresses, drained, empty replies, >50 write stalls. |
| [21. hold addressed results while the banked write interface is saturated at P=8](../src/test/scala/generator/ParallelExecutionSpec.scala#L153) | 257-element stage with variable reply delay and write-ready held until 90 then periodic; exact unique destinations/data/last, held packet incl masks/addresses, drained, empty replies, >50 write stalls. |
| [22. cancel outstanding lane responses and writes on reset then reload at P=2](../src/test/scala/generator/ParallelExecutionSpec.scala#L213) | Reset after first observed lane input; enqueued/committed zero, output absent; two fresh stressed transactions. |
| [23. cancel outstanding lane responses and writes on reset then reload at P=4](../src/test/scala/generator/ParallelExecutionSpec.scala#L213) | Reset after first observed lane input; enqueued/committed zero, output absent; two fresh stressed transactions. |
| [24. cancel outstanding lane responses and writes on reset then reload at P=8](../src/test/scala/generator/ParallelExecutionSpec.scala#L213) | Reset after first observed lane input; enqueued/committed zero, output absent; two fresh stressed transactions. |
| [25. use parallel Conv and spaced windows or compaction at P=2](../src/test/scala/generator/ParallelExecutionSpec.scala#L234) | THREE hardware builds per test: spaced reshape→pool, crossing reshape compaction→ReLU→pool, final flattened gather; exact outputs/masks/last twice. |
| [26. use parallel Conv and spaced windows or compaction at P=4](../src/test/scala/generator/ParallelExecutionSpec.scala#L234) | THREE hardware builds per test: spaced reshape→pool, crossing reshape compaction→ReLU→pool, final flattened gather; exact outputs/masks/last twice. |
| [27. use parallel Conv and spaced windows or compaction at P=8](../src/test/scala/generator/ParallelExecutionSpec.scala#L234) | THREE hardware builds per test: spaced reshape→pool, crossing reshape compaction→ReLU→pool, final flattened gather; exact outputs/masks/last twice. |
| [28. gather a view-only model without speculative stages at P=2](../src/test/scala/generator/ParallelExecutionSpec.scala#L269) | 13-element view-only gather: exact data/masks/last twice; no runtime assertion of stage count. |
| [29. gather a view-only model without speculative stages at P=4](../src/test/scala/generator/ParallelExecutionSpec.scala#L269) | 13-element view-only gather: exact data/masks/last twice; no runtime assertion of stage count. |
| [30. gather a view-only model without speculative stages at P=8](../src/test/scala/generator/ParallelExecutionSpec.scala#L269) | 13-element view-only gather: exact data/masks/last twice; no runtime assertion of stage count. |
| [31. elaborate profiling state and diagnostics only with explicit profiling enabled](../src/test/scala/generator/ParallelExecutionSpec.scala#L287) | Eight CHIRRTL variants P=1/4 × verificationF/T × profilingF/T; telemetry/prints absent unless profiling; duplicate checker depends on verification; other assertions remain. |
| [32. instantiate exactly 2P partitioned banks and P scalar chains without internal vector arithmetic](../src/test/scala/generator/ParallelExecutionSpec.scala#L308) | CHIRRTL P=2/4/8/16: exactly 2P banks, P pool/Tanh and 2P Requantize, no stored adapters/TensorMemory, invariant activation rows210, no div/rem; reject P0/3/6. |

</details>

<details><summary>model.ParallelLinearSpec — 31 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. reconstruct every original parameter from uneven banks without padding](../src/test/scala/generator/ParallelLinearSpec.scala#L79) | Host reconstruct weight/bias banks without padding for P=1/2/4/8,K1/3/7,N1/2/4/7/9. |
| [2. keep parameter banks aligned with independently stalled scalar recipients P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L91) | K5 N9 feeder with independent lane input/output stalls, lane0 held150; other lanes finish; every raw INT32 output/lane-local last, all acceptance counts, reset between runs. |
| [3. keep parameter banks aligned with independently stalled scalar recipients P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L91) | K5 N9 feeder with independent lane input/output stalls, lane0 held150; other lanes finish; every raw INT32 output/lane-local last, all acceptance counts, reset between runs. |
| [4. keep parameter banks aligned with independently stalled scalar recipients P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L91) | K5 N9 feeder with independent lane input/output stalls, lane0 held150; other lanes finish; every raw INT32 output/lane-local last, all acceptance counts, reset between runs. |
| [5. preserve exact reductions, bias wrapping, tails and repeated models K=1 N=1 P=1](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [6. preserve exact reductions, bias wrapping, tails and repeated models K=3 N=2 P=1](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [7. preserve exact reductions, bias wrapping, tails and repeated models K=5 N=4 P=1](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [8. preserve exact reductions, bias wrapping, tails and repeated models K=7 N=9 P=1](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [9. preserve exact reductions, bias wrapping, tails and repeated models K=1 N=1 P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [10. preserve exact reductions, bias wrapping, tails and repeated models K=3 N=2 P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [11. preserve exact reductions, bias wrapping, tails and repeated models K=5 N=4 P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [12. preserve exact reductions, bias wrapping, tails and repeated models K=7 N=9 P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [13. preserve exact reductions, bias wrapping, tails and repeated models K=1 N=1 P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [14. preserve exact reductions, bias wrapping, tails and repeated models K=3 N=2 P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [15. preserve exact reductions, bias wrapping, tails and repeated models K=5 N=4 P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [16. preserve exact reductions, bias wrapping, tails and repeated models K=7 N=9 P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [17. preserve exact reductions, bias wrapping, tails and repeated models K=1 N=1 P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [18. preserve exact reductions, bias wrapping, tails and repeated models K=3 N=2 P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [19. preserve exact reductions, bias wrapping, tails and repeated models K=5 N=4 P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [20. preserve exact reductions, bias wrapping, tails and repeated models K=7 N=9 P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L133) | K/N=(1,1),(3,2),(5,4),(7,9) × P=1/2/4/8; two changed inputs; exact wrapped+quantized+ReLU outputs/masks/last; partial packets, N<P. |
| [21. measure unchanged scalar work with neuron scaling at P=1](../src/test/scala/generator/ParallelLinearSpec.scala#L150) | K63 N32 twice; exact outputs; stage>0; P>1 total accepted=2016/results32 and fewer physical activation reads than logical taps. No fixed cycle baseline or scaling-ratio assertion. |
| [22. measure unchanged scalar work with neuron scaling at P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L150) | K63 N32 twice; exact outputs; stage>0; P>1 total accepted=2016/results32 and fewer physical activation reads than logical taps. No fixed cycle baseline or scaling-ratio assertion. |
| [23. measure unchanged scalar work with neuron scaling at P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L150) | K63 N32 twice; exact outputs; stage>0; P>1 total accepted=2016/results32 and fewer physical activation reads than logical taps. No fixed cycle baseline or scaling-ratio assertion. |
| [24. measure unchanged scalar work with neuron scaling at P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L150) | K63 N32 twice; exact outputs; stage>0; P>1 total accepted=2016/results32 and fewer physical activation reads than logical taps. No fixed cycle baseline or scaling-ratio assertion. |
| [25. retain separately stored requantization and element-wise stages P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L203) | K7 N9, chaining=false, two identical requests; exact outputs/masks/last for separately stored tail. |
| [26. retain separately stored requantization and element-wise stages P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L203) | K7 N9, chaining=false, two identical requests; exact outputs/masks/last for separately stored tail. |
| [27. retain separately stored requantization and element-wise stages P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L203) | K7 N9, chaining=false, two identical requests; exact outputs/masks/last for separately stored tail. |
| [28. align delayed responses and channel-spaced features under write stalls and reset P=2](../src/test/scala/generator/ParallelLinearSpec.scala#L219) | Raw K15 N9 stage; ChannelSpaced(5,8), variable replies, write hold200; first run abort30 then two full runs; physical input addresses, unique destinations/raw INT32 data/last, stable packet, reply drain. |
| [29. align delayed responses and channel-spaced features under write stalls and reset P=4](../src/test/scala/generator/ParallelLinearSpec.scala#L219) | Raw K15 N9 stage; ChannelSpaced(5,8), variable replies, write hold200; first run abort30 then two full runs; physical input addresses, unique destinations/raw INT32 data/last, stable packet, reply drain. |
| [30. align delayed responses and channel-spaced features under write stalls and reset P=8](../src/test/scala/generator/ParallelLinearSpec.scala#L219) | Raw K15 N9 stage; ChannelSpaced(5,8), variable replies, write hold200; first run abort30 then two full runs; physical input addresses, unique destinations/raw INT32 data/last, stable packet, reply drain. |
| [31. elaborate P cores with partitioned parameter rows and exactly 2P activation banks](../src/test/scala/generator/ParallelLinearSpec.scala#L285) | CHIRRTL P=2/4/8 × N2/9,K7: P Linear, zero StoredLinear,2P activation banks,2min(P,N) parameter ROMs/banks, rows=N×8, no div/rem. |

</details>

<details><summary>model.QuantizationTransitionSpec — 4 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. round, saturate and hold signed results for 1/2, zp 0->0](../src/test/scala/model/QuantizationTransitionSpec.scala#L15) | All -128..127 centered scale/zero-point results and last even while stalled; 2000-cycle bound. |
| [2. round, saturate and hold signed results for 2/1, zp 0->5](../src/test/scala/model/QuantizationTransitionSpec.scala#L15) | All -128..127 centered scale/zero-point results and last even while stalled; 2000-cycle bound. |
| [3. round, saturate and hold signed results for 1/1, zp 7->-3](../src/test/scala/model/QuantizationTransitionSpec.scala#L15) | All -128..127 centered scale/zero-point results and last even while stalled; 2000-cycle bound. |
| [4. load and execute ordered transitions around Flatten and Reshape, then restart](../src/test/scala/model/QuantizationTransitionSpec.scala#L48) | Temporary JSON explicit scales/zp around Flatten/Reshape; loaded zp5/-3, plan1 vs views-off4; exact two-step rounding/saturation output/masks/last and restart. |

</details>

<details><summary>model.SequentialExecutionSpec — 5 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. chain pooling and ReLU across a flatten alias and restart](../src/test/scala/generator/SequentialExecutionSpec.scala#L101) | Pool→ReLU→view→int16 chain; exact stage launch/finish order, source ownership, output only after final stage; final flags and two runs. |
| [2. chain a sequential-only prefix with no overlapping memory stages](../src/test/scala/generator/SequentialExecutionSpec.scala#L104) | Sequential-only/ReLU prefix; same explicit stage/ownership/drain assertions and two runs. |
| [3. stream Conv, ReLU and Requantize through stalls, final drain and repeated starts](../src/test/scala/generator/SequentialExecutionSpec.scala#L185) | Conv→ReLU→Requantize StageScheduler with input bubbles, output/final stalls, repeated start; exact payload/mask/last/busy/done each cycle; reset held first result and rerun. |
| [4. retain intermediate rounding, zero points and Tanh order in a sequential-only stage](../src/test/scala/generator/SequentialExecutionSpec.scala#L243) | Two ordered centered requantizers (8→16→8), Tanh/ReLU; independent rounding oracle; exactly N+4 cycles, full-rate and stalls; repeated stage start. |
| [5. cancel a partially filled or stalled chain on reset and reload both memories](../src/test/scala/generator/SequentialExecutionSpec.scala#L276) | Whole scalar executor reset after delays1/17/80/200; empty output/reset ownership/ready; two exact post-reset transactions. Delays do not assert which internal phase was reached. |

</details>

<details><summary>model.TensorViewSpec — 6 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. drain consecutive packed input views without stages, writes or ownership swaps](../src/test/scala/model/TensorViewSpec.scala#L99) | Three packed views: zero stages/starts/finishes/ownership swaps and exact ordered final tensor; views-off plan3. |
| [2. apply packed prefix views before memory traversal and preserve a final view](../src/test/scala/model/TensorViewSpec.scala#L110) | Prefix reshape→pool→final view: plan1 and exact values, starts/finishes/swaps/reset/reload. |
| [3. repeat spaced flattened features in weight order and retain the stored comparison path](../src/test/scala/model/TensorViewSpec.scala#L136) | Spaced Conv→Flatten→Reshape→Flatten→Linear→Requantize: plan/layout assertions; SIX simulations total P1 viewsT/F with 2/5 stages, P=2/4 viewsT/F; exact feature-weight alignment, outputs/masks/last; P1 protocol/reset helper. |
| [4. drain a spaced final view with its original block geometry](../src/test/scala/model/TensorViewSpec.scala#L182) | Spaced final view: preserve9/16 blocks, one actual stage and correct final gather; P1 protocol/reset helper. |
| [5. retain spaced channel blocks when a reshape changes rows without crossing a block](../src/test/scala/model/TensorViewSpec.scala#L189) | Compatible reshape→pool retains spaced blocks; two stages and exact pooled values; P1 protocol/reset helper. |
| [6. compact before a reshape whose downstream window crosses physical gaps](../src/test/scala/model/TensorViewSpec.scala#L199) | Cross-gap reshape compacts before next window: explicit plan storage metadata and four stages; exact values; P1 protocol/reset helper. |

</details>

<details><summary>operators.ConvSerialSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. combine scalar traversal, activation memory, weights and biases](../src/test/scala/operators/ConvSerialSpec.scala#L13) | Eight exact raw results52,60,76,84,-47,-55,-71,-79 and masks/last; held data2 cycles; bounded load/result waits. |

</details>

<details><summary>operators.ConvTest — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. apply a diagonal 2x2 kernel to a 3x3 input](../src/test/scala/operators/ConvTest.scala#L14) | Four results6,8,12,14; exact readiness and final-tap→output timing, laneValid/last, no extras after 3 cycles. Does not test window generation. |

</details>

<details><summary>operators.ConvThroughputSpec — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. accept every tap without gaps and write a result every four clocks](../src/test/scala/operators/ConvThroughputSpec.scala#L15) | 72 consecutive accepted taps,18 exact values/addressed writes, exactly 4-clock output spacing, first write two clocks after fourth tap, done. |

</details>

<details><summary>operators.FlattenTest — 10 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve 2x2x3 row-major order - test 0](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [2. preserve 1x1x1 row-major order - test 1](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [3. preserve 1x2x4 row-major order - test 2](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [4. preserve 3x1x2 row-major order - test 3](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [5. preserve &lt;random1..4&gt;x&lt;random1..6&gt;x&lt;random1..6&gt; row-major order - test 4](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [6. preserve &lt;random1..4&gt;x&lt;random1..6&gt;x&lt;random1..6&gt; row-major order - test 5](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [7. preserve &lt;random1..4&gt;x&lt;random1..6&gt;x&lt;random1..6&gt; row-major order - test 6](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [8. preserve &lt;random1..4&gt;x&lt;random1..6&gt;x&lt;random1..6&gt; row-major order - test 7](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [9. preserve &lt;random1..4&gt;x&lt;random1..6&gt;x&lt;random1..6&gt; row-major order - test 8](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |
| [10. preserve &lt;random1..4&gt;x&lt;random1..6&gt;x&lt;random1..6&gt; row-major order - test 9](../src/test/scala/operators/FlattenTest.scala#L30) | Every value in stream order plus mask and tensor last via always-ready transferTensor; dimensions are NOT hardware constructor arguments. |

</details>

<details><summary>operators.LinearTest — 10 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. compute 1 inputs and 1 outputs - test 0](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [2. compute 3 inputs and 2 outputs - test 1](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [3. compute 4 inputs and 3 outputs - test 2](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [4. compute &lt;random1..16&gt; inputs and &lt;random1..16&gt; outputs - test 3](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [5. compute &lt;random1..16&gt; inputs and &lt;random1..16&gt; outputs - test 4](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [6. compute &lt;random1..16&gt; inputs and &lt;random1..16&gt; outputs - test 5](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [7. compute &lt;random1..16&gt; inputs and &lt;random1..16&gt; outputs - test 6](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [8. compute &lt;random1..16&gt; inputs and &lt;random1..16&gt; outputs - test 7](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [9. compute &lt;random1..16&gt; inputs and &lt;random1..16&gt; outputs - test 8](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |
| [10. compute &lt;random1..16&gt; inputs and &lt;random1..16&gt; outputs - test 9](../src/test/scala/operators/LinearTest.scala#L33) | Exact wrapped32-bit bias+dot products through real memory; all output masks/last and ready/restart; watchdog. |

</details>

<details><summary>operators.MaxPoolTest — 5 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. perform 2x2 max pooling](../src/test/scala/operators/MaxPoolTest.scala#L92) | 1x4x4 K2 stride2 gives6,8,14,16; received lane-filtered sequence equals coordinate oracle. |
| [2. support multiple channels](../src/test/scala/operators/MaxPoolTest.scala#L110) | 2x3x3 K2 stride1; channel ordering equals oracle. |
| [3. support padding](../src/test/scala/operators/MaxPoolTest.scala#L131) | 1x2x2 K2 stride1 pad1; positive padded maxima equals oracle. |
| [4. handle an output count that is not a multiple of four](../src/test/scala/operators/MaxPoolTest.scala#L147) | 1x3x3 K2 stride1 produces FOUR outputs (title says non-multiple-of-four); exact maxima only. |
| [5. exclude padded zeros when all input values are negative](../src/test/scala/operators/MaxPoolTest.scala#L163) | 1x2x2 negative-only data K2/pad1; padding minimum must not introduce zero maxima. No last/explicit stable-output assertions in this suite. |

</details>

<details><summary>operators.ParameterAddressSpec — 15 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. accept externally assigned scalar work with exact response timing (conv=true, taps=1)](../src/test/scala/operators/ParameterAddressSpec.scala#L73) | Arbitrary assigned jobs 4,1,7,0,9; poisoned off-cycle parameter responses; every-cycle ready/valid/data/last plus signed INT32 wrap; two restarts and resets at 0/1/2 elapsed; fresh rerun. |
| [2. accept externally assigned scalar work with exact response timing (conv=true, taps=3)](../src/test/scala/operators/ParameterAddressSpec.scala#L73) | Arbitrary assigned jobs 4,1,7,0,9; poisoned off-cycle parameter responses; every-cycle ready/valid/data/last plus signed INT32 wrap; two restarts and resets at 0/1/2 elapsed; fresh rerun. |
| [3. accept externally assigned scalar work with exact response timing (conv=false, taps=1)](../src/test/scala/operators/ParameterAddressSpec.scala#L73) | Arbitrary assigned jobs 4,1,7,0,9; poisoned off-cycle parameter responses; every-cycle ready/valid/data/last plus signed INT32 wrap; two restarts and resets at 0/1/2 elapsed; fresh rerun. |
| [4. accept externally assigned scalar work with exact response timing (conv=false, taps=3)](../src/test/scala/operators/ParameterAddressSpec.scala#L73) | Arbitrary assigned jobs 4,1,7,0,9; poisoned off-cycle parameter responses; every-cycle ready/valid/data/last plus signed INT32 wrap; two restarts and resets at 0/1/2 elapsed; fresh rerun. |
| [5. sequence Conv(1,1,1,1,1,1,0) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L307) | Stored Conv six geometries: all ROM addresses/enables/one-cycle responses, 3 transactions each unstalled/stalled schedule in SAME build; exact output/control cycles/last and stored SHA256 trace; boundary-stall coverage and tap-per-cycle drain. |
| [6. sequence Conv(1,3,1,3,1,1,0) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L307) | Stored Conv six geometries: all ROM addresses/enables/one-cycle responses, 3 transactions each unstalled/stalled schedule in SAME build; exact output/control cycles/last and stored SHA256 trace; boundary-stall coverage and tap-per-cycle drain. |
| [7. sequence Conv(2,3,1,3,1,1,0) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L307) | Stored Conv six geometries: all ROM addresses/enables/one-cycle responses, 3 transactions each unstalled/stalled schedule in SAME build; exact output/control cycles/last and stored SHA256 trace; boundary-stall coverage and tap-per-cycle drain. |
| [8. sequence Conv(2,3,3,4,2,1,0) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L307) | Stored Conv six geometries: all ROM addresses/enables/one-cycle responses, 3 transactions each unstalled/stalled schedule in SAME build; exact output/control cycles/last and stored SHA256 trace; boundary-stall coverage and tap-per-cycle drain. |
| [9. sequence Conv(3,2,5,7,3,2,1) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L307) | Stored Conv six geometries: all ROM addresses/enables/one-cycle responses, 3 transactions each unstalled/stalled schedule in SAME build; exact output/control cycles/last and stored SHA256 trace; boundary-stall coverage and tap-per-cycle drain. |
| [10. sequence Conv(2,3,3,3,3,1,0) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L307) | Stored Conv six geometries: all ROM addresses/enables/one-cycle responses, 3 transactions each unstalled/stalled schedule in SAME build; exact output/control cycles/last and stored SHA256 trace; boundary-stall coverage and tap-per-cycle drain. |
| [11. sequence Linear(1,1) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L325) | Stored Linear K/N1/1,3/1,3/5,4/3; same every-cycle ROM/output/handshake and golden-trace comparison under both schedules;3 transactions each. |
| [12. sequence Linear(3,1) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L325) | Stored Linear K/N1/1,3/1,3/5,4/3; same every-cycle ROM/output/handshake and golden-trace comparison under both schedules;3 transactions each. |
| [13. sequence Linear(3,5) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L325) | Stored Linear K/N1/1,3/1,3/5,4/3; same every-cycle ROM/output/handshake and golden-trace comparison under both schedules;3 transactions each. |
| [14. sequence Linear(4,3) across stalls and restarts](../src/test/scala/operators/ParameterAddressSpec.scala#L325) | Stored Linear K/N1/1,3/1,3/5,4/3; same every-cycle ROM/output/handshake and golden-trace comparison under both schedules;3 transactions each. |
| [15. cancel Linear parameter responses and pending final commits on reset](../src/test/scala/operators/ParameterAddressSpec.scala#L340) | TWO builds K/N1/1,3/2; reset at 0/1/2 after acceptance, no stale output, ready; rerun full stalled trace. |

</details>

<details><summary>operators.ReLUTest — 10 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. apply ReLU to shape [1] - test 0](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [2. apply ReLU to shape [4] - test 1](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [3. apply ReLU to shape [2, 3] - test 2](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [4. apply ReLU to shape [2, 3, 4] - test 3](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [5. apply ReLU to shape [1, 8, 26, 26] - test 4](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [6. apply ReLU to shape &lt;random shape&gt; - test 5](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [7. apply ReLU to shape &lt;random shape&gt; - test 6](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [8. apply ReLU to shape &lt;random shape&gt; - test 7](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [9. apply ReLU to shape &lt;random shape&gt; - test 8](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |
| [10. apply ReLU to shape &lt;random shape&gt; - test 9](../src/test/scala/operators/ReLUTest.scala#L33) | Exact max(value,0), masks and last under always-ready transfer; no standalone downstream-stall/reset case. Large shape has5408 elements ×24. |

</details>

<details><summary>operators.RequantizeTest — 27 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. requantize shape [1] - test 0](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [2. requantize shape [10] - test 1](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [3. requantize shape [2, 3] - test 2](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [4. requantize shape [2, 3, 4] - test 3](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [5. requantize shape [4, 4] - test 4](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [6. requantize shape &lt;random shape&gt; - test 5](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [7. requantize shape &lt;random shape&gt; - test 6](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [8. requantize shape &lt;random shape&gt; - test 7](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [9. requantize shape &lt;random shape&gt; - test 8](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [10. requantize shape &lt;random shape&gt; - test 9](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [11. requantize shape &lt;random shape&gt; - test 10](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [12. requantize shape &lt;random shape&gt; - test 11](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [13. requantize shape &lt;random shape&gt; - test 12](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [14. requantize shape &lt;random shape&gt; - test 13](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [15. requantize shape &lt;random shape&gt; - test 14](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [16. requantize shape &lt;random shape&gt; - test 15](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [17. requantize shape &lt;random shape&gt; - test 16](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [18. requantize shape &lt;random shape&gt; - test 17](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [19. requantize shape &lt;random shape&gt; - test 18](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [20. requantize shape &lt;random shape&gt; - test 19](../src/test/scala/operators/RequantizeTest.scala#L105) | Exact centered-zero fixed-point oracle/round-even/clamp; min/max and filtered edge values, random inputs, masks/last; shapes are stimulus lengths only. |
| [21. exhaustively requantize all signed 8-bit input values](../src/test/scala/operators/RequantizeTest.scala#L138) | All256 signed8-bit values at scale.5,zp0; exact tie-even outputs and last, one single-element tensor per input. |
| [22. retain data and tensor metadata through output stalls](../src/test/scala/operators/RequantizeTest.scala#L163) | Five32-bit boundary values at fixed scale.003081979585335545; periodic readiness; output valid/data/last held; lane valid;100-cycle bound. |
| [23. preserve two elastic stages through fill, stalls, drain and reset](../src/test/scala/operators/RequantizeTest.scala#L219) | Independent cycle contract: exactly two occupied slots, E0/E1/E2 latency, input bubbles, simultaneous advance/refill, two occupied slots reset (stalled final), fresh restart;8→8 scale 1.5,zp5→-3,F2. |
| [24. round centered signed inputs at F=2, scale=1/4, zp=5->-3, width=8](../src/test/scala/operators/RequantizeTest.scala#L301) | Four exhaustive256-input centered conversions: independent rational oracle, positive/negative half-ties, both clamp bounds, width growth/output 16, F2/F8; periodic stalls and every-seventh/final last. |
| [25. round centered signed inputs at F=2, scale=3/2, zp=-7->5, width=8](../src/test/scala/operators/RequantizeTest.scala#L301) | Four exhaustive256-input centered conversions: independent rational oracle, positive/negative half-ties, both clamp bounds, width growth/output 16, F2/F8; periodic stalls and every-seventh/final last. |
| [26. round centered signed inputs at F=2, scale=5/4, zp=127->-128, width=16](../src/test/scala/operators/RequantizeTest.scala#L301) | Four exhaustive256-input centered conversions: independent rational oracle, positive/negative half-ties, both clamp bounds, width growth/output 16, F2/F8; periodic stalls and every-seventh/final last. |
| [27. round centered signed inputs at F=8, scale=3/8, zp=-128->127, width=8](../src/test/scala/operators/RequantizeTest.scala#L301) | Four exhaustive256-input centered conversions: independent rational oracle, positive/negative half-ties, both clamp bounds, width growth/output 16, F2/F8; periodic stalls and every-seventh/final last. |

</details>

<details><summary>operators.ReshapeTest — 11 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. reshape 2x3 to 6 - test 0](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [2. reshape 1 to 1 - test 1](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [3. reshape 2x2x3 to 4x3 - test 2](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [4. reshape 3x4 to 2x2x3 - test 3](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [5. reshape 2x3x4 to 6x4 - test 4](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [6. reshape &lt;random a×b×c&gt; to &lt;ab×c&gt; - test 5](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [7. reshape &lt;random a×b×c&gt; to &lt;ab×c&gt; - test 6](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [8. reshape &lt;random a×b×c&gt; to &lt;ab×c&gt; - test 7](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [9. reshape &lt;random a×b×c&gt; to &lt;ab×c&gt; - test 8](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [10. reshape &lt;random a×b×c&gt; to &lt;ab×c&gt; - test 9](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |
| [11. reshape &lt;random a×b×c&gt; to &lt;ab×c&gt; - test 10](../src/test/scala/operators/ReshapeTest.scala#L34) | Host equal element count; exact unchanged data/masks/last always-ready; shape inference not in DUT. |

</details>

<details><summary>operators.SoftmaxTest — 10 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. match reference for 1 elements - test 0](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [2. match reference for 4 elements - test 1](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [3. match reference for 10 elements - test 2](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [4. match reference for 13 elements - test 3](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [5. match reference for &lt;random1..32&gt; elements - test 4](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [6. match reference for &lt;random1..32&gt; elements - test 5](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [7. match reference for &lt;random1..32&gt; elements - test 6](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [8. match reference for &lt;random1..32&gt; elements - test 7](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [9. match reference for &lt;random1..32&gt; elements - test 8](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |
| [10. match reference for &lt;random1..32&gt; elements - test 9](../src/test/scala/operators/SoftmaxTest.scala#L71) | Independent sampled quantized-exp/sum/divide-round-even oracle, exact every output/mask/last; no extra output and ready for next input; cycles logged/watchdog. No multidimensional grouping. |

</details>

<details><summary>operators.TanhTest — 11 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. apply Tanh to shape [1] - test 0](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [2. apply Tanh to shape [10] - test 1](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [3. apply Tanh to shape [2, 3] - test 2](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [4. apply Tanh to shape [2, 3, 4] - test 3](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [5. apply Tanh to shape &lt;random shape&gt; - test 4](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [6. apply Tanh to shape &lt;random shape&gt; - test 5](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [7. apply Tanh to shape &lt;random shape&gt; - test 6](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [8. apply Tanh to shape &lt;random shape&gt; - test 7](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [9. apply Tanh to shape &lt;random shape&gt; - test 8](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [10. apply Tanh to shape &lt;random shape&gt; - test 9](../src/test/scala/operators/TanhTest.scala#L44) | Exact math.tanh→Math.round/clamp, mask/last on random signed inputs. Fixed cases1 and 3 instantiate IDENTICAL LUT/DUT; only lengths10 vs24 differ. |
| [11. match Tanh across the complete activation input range](../src/test/scala/operators/TanhTest.scala#L63) | All256 signed inputs for fixed case 0 LUT; exact output/masks/last, VCD off. |

</details>

<details><summary>operators.common.DivideRoundEvenSpec — 4 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve exact rounding, latency and restart at widths 1/1/1](../src/test/scala/operators/common/DivideRoundEvenSpec.scala#L16) | Independent quotient/remainder ties-even oracle; busy/valid on EVERY iteration and exact latency, ignore start while busy, result held after valid pulse; reset busy operation clears result/busy/valid and no ghost completion. |
| [2. preserve exact rounding, latency and restart at widths 8/5/8](../src/test/scala/operators/common/DivideRoundEvenSpec.scala#L16) | Independent quotient/remainder ties-even oracle; busy/valid on EVERY iteration and exact latency, ignore start while busy, result held after valid pulse; reset busy operation clears result/busy/valid and no ghost completion. |
| [3. preserve exact rounding, latency and restart at widths 7/9/8](../src/test/scala/operators/common/DivideRoundEvenSpec.scala#L16) | Independent quotient/remainder ties-even oracle; busy/valid on EVERY iteration and exact latency, ignore start while busy, result held after valid pulse; reset busy operation clears result/busy/valid and no ghost completion. |
| [4. preserve exact rounding, latency and restart at widths 33/30/8](../src/test/scala/operators/common/DivideRoundEvenSpec.scala#L16) | Independent quotient/remainder ties-even oracle; busy/valid on EVERY iteration and exact latency, ignore start while busy, result held after valid pulse; reset busy operation clears result/busy/valid and no ghost completion. |

</details>

<details><summary>operators.common.MACTest — 7 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. preserve signed extremes, wrapping, enable and reset for 8/16](../src/test/scala/operators/common/MACTest.scala#L15) | Signed min/max, finite-width expected wrap, first/enable priority, held disabled accumulator, synchronous reset overrides enabled product, post-reset reuse. |
| [2. preserve signed extremes, wrapping, enable and reset for 8/32](../src/test/scala/operators/common/MACTest.scala#L15) | Signed min/max, finite-width expected wrap, first/enable priority, held disabled accumulator, synchronous reset overrides enabled product, post-reset reuse. |
| [3. preserve signed extremes, wrapping, enable and reset for 16/32](../src/test/scala/operators/common/MACTest.scala#L15) | Signed min/max, finite-width expected wrap, first/enable priority, held disabled accumulator, synchronous reset overrides enabled product, post-reset reuse. |
| [4. compute MAC operation correctly](../src/test/scala/operators/common/MACTest.scala#L56) | Ten independent first products vs signed multiplication. |
| [5. start a new accumulation when first is high](../src/test/scala/operators/common/MACTest.scala#L80) | Two successive first products replace accumulation. |
| [6. not update the accumulator when enable is low](../src/test/scala/operators/common/MACTest.scala#L110) | Disabled cycle holds previous product despite changed operands. |
| [7. accumulate the result correctly over multiple cycles](../src/test/scala/operators/common/MACTest.scala#L141) | Five random multiply-accumulate steps vs exact running sum (fits32 bits). |

</details>

<details><summary>testutil.ReferenceSourceSpec — 8 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. keep missing ONNX references isolated from integer and legacy vectors](../src/test/scala/testutil/ReferenceSourceSpec.scala#L14) | Missing ONNX never falls back to integer/legacy. |
| [2. use the selected source in the forked test JVM](../src/test/scala/testutil/ReferenceSourceSpec.scala#L21) | Selected property controls forked-JVM directory (self-consistency, not independent forwarding proof). |
| [3. reject an unknown source instead of using integer vectors](../src/test/scala/testutil/ReferenceSourceSpec.scala#L27) | Unknown source rejected. |
| [4. validate a complete manifest before simulation and reject changed parameters on the next call](../src/test/scala/testutil/ReferenceSourceSpec.scala#L80) | Strict corpus passes; subsequent altered parameter hash rejected with contextual expected/observed error. |
| [5. require exact canonical indices instead of taking the first available vector](../src/test/scala/testutil/ReferenceSourceSpec.scala#L90) | Missing000 even if001 present rejected; altered file set rejected. |
| [6. reject mismatched precision in the shared preflight](../src/test/scala/testutil/ReferenceSourceSpec.scala#L101) | Precision mismatch rejected. |
| [7. reject altered tensor metadata even with legacy compatibility enabled](../src/test/scala/testutil/ReferenceSourceSpec.scala#L111) | Altered shape rejected with legacy off AND on. |
| [8. require explicit legacy compatibility and never guess ONNX provenance](../src/test/scala/testutil/ReferenceSourceSpec.scala#L124) | Missing manifest rejected by default, explicit integer legacy allowed with UNVERIFIED status; ONNX legacy source separation retained. |

</details>

<details><summary>testutil.SimulationBackendSpec — 2 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. honor the selected backend without requiring a caller backend annotation](../src/test/scala/testutil/SimulationBackendSpec.scala#L21) | Selected Verilator annotation agrees with property, including empty caller annotations. |
| [2. simulate registered behavior with independent C++ units and bounded build jobs](../src/test/scala/testutil/SimulationBackendSpec.scala#L27) | Registered37/92 output; on Verilator verify executable ran, separate .o units/no __ALL.cpp, effective5000 split overrides caller1, compiler jobs=visible CPUs, native context threads1. Native-only assertions do not run under Treadle. |

</details>

<details><summary>testutil.TensorTransferSpec — 4 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. bound blocked input loading and report transaction state](../src/test/scala/testutil/TensorTransferSpec.scala#L28) | Blocked load bound 3: precise accepted counts and valid/ready/last/mask/data failure diagnostics. |
| [2. preserve handshake cycle counts when input readiness is delayed](../src/test/scala/testutil/TensorTransferSpec.scala#L41) | Delayed-ready successful load exactly 5 cycles, valid withdrawn on finish. |
| [3. bound missing outputs and report accepted counts](../src/test/scala/testutil/TensorTransferSpec.scala#L49) | Missing outputs bound 3: drain failure and accepted counts/context. |
| [4. include accepted transfers in both phase budgets even without stalls](../src/test/scala/testutil/TensorTransferSpec.scala#L62) | Budgets include accepted handshakes: two transfers with budget 1 fail after 1 in both load/drain, correct partial counts. |

</details>

<details><summary>top.InferenceCyclesSpec — 15 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. freeze before output stalls, restart and cancel reset transactions for 5 elements P=1](../src/test/scala/top/InferenceCyclesSpec.scala#L51) | Counter invalid/zero idle reset; starts after full committed input; increments0/1, freezes BEFORE first output; no load/output stall effect; resets partial input, active compute, completed stalled tensor; exact outputs/last and replacements. |
| [2. freeze before output stalls, restart and cancel reset transactions for 17 elements P=1](../src/test/scala/top/InferenceCyclesSpec.scala#L51) | Counter invalid/zero idle reset; starts after full committed input; increments0/1, freezes BEFORE first output; no load/output stall effect; resets partial input, active compute, completed stalled tensor; exact outputs/last and replacements. |
| [3. freeze before output stalls, restart and cancel reset transactions for 5 elements P=2](../src/test/scala/top/InferenceCyclesSpec.scala#L51) | Counter invalid/zero idle reset; starts after full committed input; increments0/1, freezes BEFORE first output; no load/output stall effect; resets partial input, active compute, completed stalled tensor; exact outputs/last and replacements. |
| [4. freeze before output stalls, restart and cancel reset transactions for 17 elements P=2](../src/test/scala/top/InferenceCyclesSpec.scala#L51) | Counter invalid/zero idle reset; starts after full committed input; increments0/1, freezes BEFORE first output; no load/output stall effect; resets partial input, active compute, completed stalled tensor; exact outputs/last and replacements. |
| [5. freeze before output stalls, restart and cancel reset transactions for 5 elements P=4](../src/test/scala/top/InferenceCyclesSpec.scala#L51) | Counter invalid/zero idle reset; starts after full committed input; increments0/1, freezes BEFORE first output; no load/output stall effect; resets partial input, active compute, completed stalled tensor; exact outputs/last and replacements. |
| [6. freeze before output stalls, restart and cancel reset transactions for 17 elements P=4](../src/test/scala/top/InferenceCyclesSpec.scala#L51) | Counter invalid/zero idle reset; starts after full committed input; increments0/1, freezes BEFORE first output; no load/output stall effect; resets partial input, active compute, completed stalled tensor; exact outputs/last and replacements. |
| [7. report the real ModelTop measurement through the FPGA UART wrapper raw=false at P=1](../src/test/scala/top/InferenceCyclesSpec.scala#L149) | FPGATop pin/reset-before-clock wrapper + real tiny ModelTop: five signed UART input/output bytes, raw LUT optional,8 cycle bytes >0 and same across two requests with input pauses; final idle TX. No Mini PLL. |
| [8. report the real ModelTop measurement through the FPGA UART wrapper raw=true at P=1](../src/test/scala/top/InferenceCyclesSpec.scala#L149) | FPGATop pin/reset-before-clock wrapper + real tiny ModelTop: five signed UART input/output bytes, raw LUT optional,8 cycle bytes >0 and same across two requests with input pauses; final idle TX. No Mini PLL. |
| [9. report the real ModelTop measurement through the FPGA UART wrapper raw=false at P=2](../src/test/scala/top/InferenceCyclesSpec.scala#L149) | FPGATop pin/reset-before-clock wrapper + real tiny ModelTop: five signed UART input/output bytes, raw LUT optional,8 cycle bytes >0 and same across two requests with input pauses; final idle TX. No Mini PLL. |
| [10. report the real ModelTop measurement through the FPGA UART wrapper raw=true at P=2](../src/test/scala/top/InferenceCyclesSpec.scala#L149) | FPGATop pin/reset-before-clock wrapper + real tiny ModelTop: five signed UART input/output bytes, raw LUT optional,8 cycle bytes >0 and same across two requests with input pauses; final idle TX. No Mini PLL. |
| [11. report the real ModelTop measurement through the FPGA UART wrapper raw=false at P=4](../src/test/scala/top/InferenceCyclesSpec.scala#L149) | FPGATop pin/reset-before-clock wrapper + real tiny ModelTop: five signed UART input/output bytes, raw LUT optional,8 cycle bytes >0 and same across two requests with input pauses; final idle TX. No Mini PLL. |
| [12. report the real ModelTop measurement through the FPGA UART wrapper raw=true at P=4](../src/test/scala/top/InferenceCyclesSpec.scala#L149) | FPGATop pin/reset-before-clock wrapper + real tiny ModelTop: five signed UART input/output bytes, raw LUT optional,8 cycle bytes >0 and same across two requests with input pauses; final idle TX. No Mini PLL. |
| [13. capture simultaneous start/completion for a view-only model at P=1](../src/test/scala/top/InferenceCyclesSpec.scala#L201) | View-only simultaneous start/completion captured; valid/frozen counter, two exact output tensors; does not assert a particular count value. |
| [14. capture simultaneous start/completion for a view-only model at P=2](../src/test/scala/top/InferenceCyclesSpec.scala#L201) | View-only simultaneous start/completion captured; valid/frozen counter, two exact output tensors; does not assert a particular count value. |
| [15. capture simultaneous start/completion for a view-only model at P=4](../src/test/scala/top/InferenceCyclesSpec.scala#L201) | View-only simultaneous start/completion captured; valid/frozen counter, two exact output tensors; does not assert a particular count value. |

</details>

<details><summary>top.ModelTopTest — 1 cases</summary>

| Source / case | Direct assertions and expected result |
| --- | --- |
| [1. match references and measure inference cycles](../src/test/scala/top/ModelTopTest.scala#L67) | Strict preflight and exact tensor shapes/counts; all signed data, masks and final last; bounded input/output progress; two vectors without reset; inferenceCycles.valid. Cycle count printed without fixed expected value, stall/reset not injected in this suite. |

</details>


## B. Functional coverage matrix

**D** = directly asserted for the specified configuration; **I** = exercised or monitored without the specific condition/expected property being established; **M** = missing meaningful direct assertion. A D entry is bounded evidence for the listed cases, not exhaustive coverage of the module. Paths under `generator/` sometimes declare `package model`; the fully qualified names in A are authoritative.

| Hardware feature / requirement | Directly asserted coverage (D) | Indirect exercise / limitations (I) | Missing or insufficient part (M) |
| --- | --- | --- | --- |
| Scalar Conv arithmetic, signed operands and bias | `ConvTest`; external Conv and stored Conv families in `ParameterAddressSpec`; `ConvSerialSpec` | Tailed Conv integration can saturate or clamp arithmetic errors | No reason to add another broad random scalar Conv suite; preserve exact raw tests |
| Current banked Conv reductions | `ParallelConvSpec` C0–C6 P=2/4/8; raw delayed-response stage family | Main family uses ReLU/scale and extreme biases, hiding some raw changes | Independently forced per-recipient acceptance skew in **buffered** broadcast; D2 |
| Buffered row caching, reuse, padding | Current raw stage family asserts no duplicate fetched input, all pixels fetched once, no padded physical reads; C0/C5/C6 assert numerical results | No cache-slot/tag/refill oracle for sliding reuse/eviction across many output rows; C5/C6 correctness may be obscured by tail | Small raw multi-row sliding/stride test with physical refill oracle; D3 |
| Old direct-window Conv arbitration | Legacy `ConvFeederHarness` tests exact outputs, independent progress, broadcasts and waits | `ConvParameterDelivery` bypassed by current P>1 Conv; not current buffered-stage evidence | Do not fill a supposed current parameter-arbitration gap on an obsolete path; C6 |
| Gemm/Linear scalar computation | `LinearTest`, external/stored `ParameterAddressSpec`, `ParallelLinearSpec` raw feeder/stage | QAT Gemm becomes supported Linear metadata; not arbitrary ONNX Gemm attributes | Negative acceptance/rejection coverage for unsupported attribute/shape combinations; D7 |
| Banked Linear partition/delivery | `ParallelLinearSpec` host reconstruction; P=2/4/8 independently stalled raw recipients; delayed spaced raw stage; parameter capacity structure | Full-model tailed tests can saturate | Dedicated deep **partitioned** ROM boundary-crossing integration, D8 |
| ReLU | `ReLUTest` exact signed32 max; chain/stage suites | Shape-only repetitions instantiate same core; seeded samples need not include exact zero/min/max | Small deterministic signed extremes/zero + held metadata case when consolidating, D10 |
| Requantize / transitions | `RequantizeTest` exhaustive signed8 rational cases, positive/negative ties, saturation, nonzero zero points, width growth; two-slot cycle/reset contract; `QuantizationTransitionSpec` ordered conversions | Random configurations mostly center at zero and share Scala constant rounding with DUT | Constant-construction cross-language tie/domain policy, D11; invalid-lane metadata, D12 |
| MaxPool | `MaxPoolTest` signed negative padding; `LayerMemorySpec` 8-bit minimum in 32-bit RAM; `PoolAddressSpec`; `LaneTraversalSpec`; parallel pool executor | MaxPool standalone outputs always ready; its “non-multiple-of-four” input produces4 outputs and runs P1 | Small scalar reducer output-stall/active-reset case if replacing large pool coverage; D10 |
| Flatten / Reshape stream behavior | Identity data/order/mask/last in standalone suites | Hardware has no shape arguments; standalone tests do not test inference of shape | Shape validation belongs in host loader/planner tests, D7 |
| View elimination and compaction | `SchedulingPlanSpec`; `TensorViewSpec` explicit stage/swap/layout assertions and exact output; P=2/4 view toggles; `ParallelExecutionSpec` P=2/4/8 spaced/compact/final paths | Parallel “without speculative stages” test checks only output, not zero launches | Optional runtime zero-stage assertion in existing small P>1 view case, D13 |
| Softmax arithmetic and divider | `SoftmaxTest` exact quantized reference P=1/N1..32; divider widths/latency/start-ignore/reset; `ci_softmax_int8` reviewed approximation arrays | One-dimensional groups only; no universal ONNX equivalence; cycle limit is watchdog | Multidimensional non-final axis grouping, nonuniform logits in banked fallback, reset mid-pass/division; D4 |
| Tanh | Complete256-entry input range for one LUT; random LUT configurations; chain centered Tanh order | Standalone zp=0; custom integration uses nonzero zp; duplicate LUT at fixed cases1/3 | Exhaustive one centered LUT useful when pruning random scales; D10 |
| Other supported computation | ReLU, Requantize, Flatten/Reshape, Tanh, Softmax, Conv, Linear, MaxPool covered above | Add/LeakyRelu/Sigmoid and standalone extracted Relu are not accepted model types; fused ReLU is expanded | Unsupported operators/residual branches are future features, not current missing hardware regression coverage |
| P1 activation memory read/write lifecycle | `TensorMemoryTest`: fill/full, signed data, one-cycle response, disabled padding, release/clear, clear with accepted response | Bank storage physically inferred on FPGA is separate evidence | Mid-read reset at primitive boundary is less explicit than executor reset; use small component test if changes touch it |
| Ping-pong ownership, addressed layout | `MemoryHandlerSpec` explicit final-write source swap; `SequentialExecutionSpec` status order; `TensorViewSpec` exact swap counts | Saved-model final output correctness also traverses ownership | No blanket ownership gap; focus D1/D5 on untested mode/events |
| Bank mapping/capacity/no replication | `BankedActivationMemorySpec` probes physical rows/ports; structural rows/invariants; `ParallelExecutionSpec` and parameter structure cases | Structural checks do not establish placed BRAM primitives or timing | P32 absent; P16 structural only, D6 |
| Bank conflicts, broadcasts, ordered variable-latency replies | Banked memory80-transaction tests, slot saturation, exact physical-read count, tag/data while stalled; younger-bank bypass single-port; dispatcher credits/independent consumers | Dual P=2/P8 unit runs; bypass assertion intentionally not run in dual mode | P4 dual-port behavioral case and negative mode cases; D1 |
| Single-port bank arbitration | P=1/2/4/8 memory behavior/invalid cases and activation-bank one-cycle unit | P1 model scheduler uses different TensorMemory path from P1 fabric unit | P1 fabric test is component coverage, not a reason to remove production P1 MemoryHandler tests |
| True dual-port RAM implementation | P=2/P8 bank-memory cases use `DualPortRAM(useFpgaRam=true)` → `RamTdpWf.v`; simultaneous port issue and exact readback/commits; P=2/4/8 structural counts | P4 currently structure only; cross-buffer concurrency exercised; disabled `q` need not be tested as a valid transaction | D1 mode integration/negative cases; no demand to test undefined cross-port write/read collisions |
| Parameter ROM depth banking | `ParameterMemorySpec` reconstructs all words at six depths, exact latency/enable hold and every 4K boundary; signed values covered elsewhere | 466944/715008 depths impose many ROM instances/initialization files; do not infer physical hard-cascade safety from simulation | Mixed width boundary case/deep lane bank integration D8; synthesis evidence separately required |
| Stream buffering and arbitration | Direct read first/middle/final hold; dispatcher reserve/fabric timing boundary, saturation, retire/refill, reset; stage output packet held/unique addresses; UART packer/serializer | Hardware assertions catch stimulated stable-payload failures; logs/hashes printed by bank/dispatcher tests are not fixed golden expectations | Target exact FIFO wrap/retire/refill in fabric and skew in buffered Conv, D2/D5 |
| Sequential stage execution | `SequentialExecutionSpec`, planner, shared Conv and stored Conv | Some tests' names promise stage barriers but only assert final output | Retain explicit source/finish/order assertions, not just final numerical comparisons |
| Banked stage transitions and draining | `ParallelExecutionSpec` stage ordering, metrics drain+commit equality at finish; bank fabric held-read fence; delayed raw stage drains replies | Scalar chain fixture is one grouped stage; pool fixture normally one grouped stage; multiple-stage CI chain largely asserts final output | Force buffered-Conv→different head transition with blocked final commit/read; D5 |
| Valid/ready, stable stalled payload | Requantize/stage/dispatcher/banked memory checks; UART bridge full/partial input; core address golden traces | Always-ready numerical suites are not separate stall verification | Invalid-lane propagation where legally accepted, D12 |
| Reset during execution | External cores, stored Linear, Requantize, divider, direct dispatcher, bank fabric reset/restart; scalar whole executor delays; banked pool first-lane reset; buffered stage refill/replay aborts | Some abort points are fixed delays without asserting active phase; full current ModelTop reference suite does not inject reset | Deterministic named phase coverage and Softmax pass cancellation, D4/D5 |
| Consecutive inference / completion | Most integrations use ≥2 requests; ModelTop two external vectors, source/ready restored in focused suites; UART two unguarded requests | No concurrent inferences promised: execution intentionally serial | No request to add unsupported overlapping inferences |
| Signed arithmetic / overflow | MAC signed extremes/wrapping at 8/16,8/32,16/32; external Conv/Linear poison responses and INT32 wrap; banked raw Linear/Conv outputs | 8×8→32 accumulation overflow itself would require huge reductions; extreme biases test final32-bit wrap | Do not recommend huge end-to-end accumulator overflow network; narrow accumulator MAC test is efficient evidence |
| Rounding/saturation/order | Exhaustive centered requantization, divider ties, chain double rounding, JSON transition and view order | Scala-vs-NumPy constant tie semantics remain a separate limit | D11 small policy tests; preserve exact oracle comparisons |
| P1 scalar support | All operator/scalar memory/controller tests and chain model reference job | P1 bank fabric alone is not scalar executor | Retain P1 after optimization; P=1/P>1 boundary is necessary repetition |
| P=2/P4 banked support | Current executor, Linear/Conv, pool/sequential, view, raw-input, UART/inference counter, strict node/model chain jobs | Default single-port; optional dual mode not selected globally in workflow | D1 optional dual executor integration |
| P8 simulation support | Conv/Linear/execution/lane/dispatcher/banked memory simulations | Strict saved-model CI job onlyP=1/2/4; earlier physical reports do not validate current buffered path | Preserve representative P8 every PR; moving all P8 extended would defer detection; D6 |
| P16 / P32 | P16 CHIRRTL executor and CHIRRTL/SV activation-bank structure | No checked-in P16 behavioral tests; no P32 coverage in current Scala sources | Small elaboration/bank geometry checks for 32 only if claiming it; tiny P16 behavioral test if supported, D6 |
| Nondivisible tensor dimensions / OC<P | Conv seven geometries, K/N matrix,257-element chain,105→63 pool, singleton P4, capacity 1 fabric | Coverage type differs: activation lanes, channels and feature reductions are distinct | Do not collapse all “partial” tests into one case |
| Partial final transfer / lane ordering | `receiveTensor` exact prefix mask/last across P; `ParallelExecutionSpec` explicit held mask/data; UART5/P4 and 257/P=2/4 | Partial scalar operator tensors do not verify parallel masks | Keep explicit higher-P and N<P examples; D12 legal inactive scalar packets remain distinct |
| Model loading and construction | `ModelLoaderTest` nonempty/parameter lengths; planner tests; actual loaded fixtures in many suites | Most printed loader fields not asserted; Chisel `require` checks often exercised only positively | Small negative/normalization host tests, D7 |
| Model numerical reference agreement | Every node (integer) and final ModelTop (selected source); predecode lengths; manifest/precision/source hashes | Hashes prove corpus consistency, not independent arithmetic truth; integer software intentionally mirrors hardware | Retain exact selected-source comparison; no tolerance and no automatic vector regeneration |
| Generated-reference validation | `ReferenceSourceSpec`; shared Python `verification.reference.provenance`; Python tests cover more manifest mutations | Node vectors in ONNX directories still integer; CI checks entire counterpart cohorts too | Eliminating duplicate simulations must preserve both-source preflight and node completeness guards |
| Model cycle accounting | `InferenceCyclesSpec` direct counter contract and transport metadata; raw input cycles invariant to input stalls | `ModelTopTest` only valid+logged cycles; `ParallelConv/Linear` benchmarks only stage>0/count/read assertions | No current fixed throughput baseline for buffered Conv or all P; D9 |
| Board clock/reset / CDC / physical inference | Outside this Scala suite; Mini vendor simulation and Vivado workflows documented in `docs/fpga.md` | Tiny FPGATop harness does not include `ShengtengMiniTop` PLL/lock sequence | Keep separate physical/vendor evidence; do not claim this audit verifies CDC, routed timing or board operation |

### Supporting infrastructure and non-suite files

`NodeTop`, `NodeReferenceModel`, `HandlerHarness`/`OperatorStorage`, `operators.MemoryHarness`, `WindowConfigPokes`, `TestUtils`, `ReferenceUtils`, `RandomTestUtils` and `SimulationBackend` are support code, not additional ScalaTest suites. `fpga.InputQuantizerSynthesis` is a `Test / runMain` application producing wrapper comparison RTL, not a CI-discovered test. All 57 Scala test-directory files were inspected; the 47 suites match the reviewed inventory by package/class, including five `generator/` files declaring `package model`.

`ci.generate_models` builds synthetic ONNX through the real extractor; the four resource fixtures test plans/layouts, while `ci_chain_int8` and `ci_softmax_int8` supply strict vector cohorts. The chain’s 11 expanded nodes are enumerated in A2. `verification/generate_reference.py` and `verification/reference/{graph,operators,onnx_reference,provenance}.py` define integer/ONNX expectations and manifest checks; node outputs remain integer under either selected directory. `tests/input_quantization_fixture.py` makes three disposable QAT exports after calibration, with seed 7; all three have LUT tests but only the selected first fixture receives ModelTop integration. No production model training is part of current CI hardware-fixture preparation.

## C. Redundancy report

Confidence evaluates the source-backed overlap, **not a promised runtime saving**. No removal is recommended solely because two tests instantiate the same module. “Consolidate” means preserve distinct stimuli/assertions in one compiled DUT where configuration permits; changes remain proposals.

| ID / classification | Tests involved and exactly duplicated verification | Unique verification to retain | Recommendation / confidence |
| --- | --- | --- | --- |
| C1 — substantial overlap, identical hardware builds | Ten `ReLUTest` shape cases all instantiate `ReLU(32)`; only input count changes, same random max oracle/mask/last helper | Singleton and long consecutive tensors; signed width; exact zero/extreme boundaries not guaranteed by randomness | **Consolidate** all selected lengths into one DUT, deterministic boundaries plus bounded mixed stream. Reduce5408×24 workload only after replacing its repeated-value coverage with explicit boundaries. High; 10→1 native builds mechanically available |
| C2 — substantial overlap within each suite; equivalent wire behavior across two modules | Ten `FlattenTest` cases instantiate `Flatten(8)`; eleven `ReshapeTest` instantiate `Reshape(8)`. Shape is never passed to DUT; both cores are stream wires | Each public builder/module can be miswired independently; singleton/final metadata; host reshape/alias layout semantics are elsewhere | **Consolidate** to one hardware instance per class, with multiple lengths and a stalled packet. Keep planner/view integrations and shape validation. High; 21→2 builds, not removal of one module’s contract |
| C3 — substantial overlap of arithmetic stimuli | `TanhTest` fixed indices1/3 use identical8-bit `.1→1/127` LUT and zp0; fixed index 0 random test and complete256-input case use same LUT | Other scales build genuinely different tables; exhaustive first LUT closes coverage independently of random values | **Consolidate** indices1/3; include complete input-range check in first LUT’s existing simulation. Other random scales are candidates for deterministic representative tables, not automatically redundant. High for two repeated LUT builds; medium for reducing scales |
| C4 — substantial overlap with limited metadata difference | `RequantizeTest` exhaustive8→8 scale.5/zp0 versus `QuantizationTransitionSpec` first 8→8 scale.5/zp0: same defaultF32, all 256 data and same round-even oracle | Former emits256 single-packet tensors and VCD; latter one 256-packet tensor with periodic stalls and final last | **Consolidate** both tensor-boundary/stall schedules in one build. Keep other scale/zp and F2/F8 independent rational cases. High; not exact duplication of assertions |
| C5 — substantial overlap, same DUT but meaningful schedules | `ParallelExecutionSpec` 16 main cases = P=1/2/4/8 × poolF/T × stallsF/T, two inferences each | Unstalled physical traffic/count behavior vs held-payload checks and stall sensitivity; scalar and banked implementations differ | **Consolidate** stallsF/T inside one test/build per P/pool, retaining both sets of assertions and changed inputs. 16→8 builds; no need to move P8 off PR. High |
| C6 — obsolete path relative to production executor; not equivalence to current buffered tests | Three `ParallelConvSpec` legacy `ConvFeederHarness` parameter broadcast/arbitration cases P=2/4/8; instantiate `ConvParameterDelivery` directly | Unique RR/divergent-window arbitration for earlier direct-window component. Current buffered Conv instead has dedicated channel ROMs and an activation tap broadcast | **Remove from required production-path matrix after agreeing legacy component support policy**; replace required confidence with D2 current buffered handshake test. Do not retain expensive tests solely for superseded scheduling, or suggest stronger tests for its no-longer-used arbitration. High production reachability, medium removal policy |
| C7 — substantial overlap of primitive operation tests | Four older random8/32 `MACTest` cases overlap deterministic8/32 extremes/first/disable/reset family | Random algebra distribution and five-step accumulation; deterministic other widths uniquely verify actual wrapping | **Consolidate** older schedules in the8/32 DUT already built, or keep bounded random accumulation there. Do not remove width 8/16 overflow or16/32 product-width case. High |
| C8 — complementary coverage with identical harness elaboration | `ConvChannelAddressSpec` and `ConvThroughputSpec` share same hardware/weights; input 0..15 versus1..16 | Address spec checks all tap metadata, writer stalls, both output planes, mirror gaps. Throughput checks72 consecutive taps, exact4-clock write cadence and drain latency | **Consolidate** schedules into same harness build, retain both coordinate/stall and throughput assertions; reset harness mirror/done between schedules. Medium: test harness reset must be verified first |
| C9 — complementary coverage | `DirectMemoryReadSpec` two cases compile same harness, `MemoryHandlerSpec`/`LayerMemorySpec` similar shared RAM path | Exact one-cycle/full-throughput vs stalled response first/middle/final; ping-pong address/ownership routing; Conv/Pool padding and width-specific minimum | **Keep functionality**, optionally consolidate only the two direct-reader schedules with clear/reload. Do not remove padding/ownership integrations. High on keeping, medium on consolidation |
| C10 — necessary repetition across real configuration paths | `ConvTest`, `ConvSerialSpec`, `ParameterAddressSpec`, scalar execution, banked raw stages | Arithmetic timing vs real activation traversal/storage vs exact enabled parameter addresses/poisoned response vs grouped scheduling/buffered Conv | **Keep** distinct boundary checks. A diagonal manual-tap case is not a substitute for channel traversal or cache behavior. High |
| C11 — substantial overlap in setup, complementary negative triggers | Nineteen invalid bank-memory transaction cases P=1/2/4/8; four legal behavior families per configuration each compile a new fabric | Different invalid trigger and assertion; legal families cover independent commits/conflicts/reset/capacity 1. ParameterP1 vsP>1 may affect address widths/ports | **Consolidate compatible legal tests** using same capacity/slots with reset/reconfigure; for invalid cases a simulator exits on assertion, so one failed DUT cannot simply continue. Consider tiny complete negative setP=1/P4 and a representative P8 negative only after documenting untested parameter-specific assertions. Medium; no blanket deletion or fragile catch-and-continue |
| C12 — necessary repetition plus reducible scale stress | `ParameterMemorySpec` six depths, especially466944 and 715008 | Depth1,32-bit data,4097 partial bank,65537 high tag bit; every boundary at two large production-like depths protects chunking/tag selection and file completeness | **Keep** all host reconstruction/file-integrity cases cheaply; keep hardware at 1,912,4097,65537. Candidate full-depth hardware cases extended **only after** D8 and host high-bit checks preserve PR coverage; large-depth mux behavior then detected later. Medium, requires benchmark and explicit tradeoff review |
| C13 — exact duplicated effective reference simulation across sources | CI `ci_chain_int8` integerP1 and ONNXP1 run the same loader,11 `NodeTop` cases and final ModelTop with same model/input/P/F/verification. CI asserts paired inputs/final outputs byte-identical; node vectors are integer on both runs | ONNX directory resolution and strict validation are distinct trust boundaries; current second invocation indirectly checks Scala source-property forwarding. Native build may differ in temporary paths/cache hits, not hardware behavior | **Consolidate reference sources in one model build**: validate/decode both cohorts, assert source identity and equality, run same outputs against both exact expectations; retain11 integer node cases once. Removing the source invocation without replacement loses an integration check. High equivalence, medium implementation |
| C14 — exact host-only duplication | `ModelLoaderTest` four chain invocations differs only P/source, unused by loader; parameter-length assertion repeated twice inside its one case | Softmax fixture has a different model and should load too; printed fields are not verification | **Run once per artifact**, retain stronger small host tests D7. Very low runtime payoff; high confidence |
| C15 — necessary repetition across node versus graph boundaries | `ModelReferenceTest` versus `ModelTopTest`, including chainP=1/P=2/P4 | Nodes expose raw intermediate numerical failures; complete model covers stage/group/ownership/alias/precision propagation; NodeTopP1 uses standalone memory harness, P>1 production isolated executor | **Keep** complete model P=1/2/4 and node correctness, initially all 11 nodes at each P. Later reduce repeated shape-only node simulations only with replacement host/builder coverage and explicit lost raw-format checks. High; model job is smaller than unit job |
| C16 — complementary coverage; minor reducible linear-only path | `MemoryHandlerOperatorsSpec` raw identity LinearP=1/2/4 vs `ParallelLinearSpec` K/N matrix; Softmax half vs chain model | Raw route tests same shared-handler entry; equal-logit Softmax followed by ReLU/round tail is unique grouped scalar-fallback integration and not redundant with standalone Softmax | **Keep** Softmax integration; optionally consolidate raw Linear-only assertion into existing K3/N2 Linear route test. Add nonuniform fallback case D4 before trimming. Medium |
| C17 — complementary levels | `TensorViewSpec`, `ParallelExecutionSpec` spaced/compact/final at P=2/4/8, `ReadLayoutSpec`, `SchedulingPlanSpec` | Host view decisions vs controller addresses vs exact swap counts/reset at P1 vs actual banked gathering/compaction | **Keep** current distinct boundaries. Pair view toggles only when same RTL really results; eliminateViews=false usually changes RTL and cannot reuse same build. High |
| C18 — substantial size repetition, necessary transport configurations | `TensorUartBridgeSpec` 784-byte requests at P=1/2/4;257-byte LUT cases;784-output case; `UartSpec`50/100MHz | Full/partial packing, integer/raw conversion, stop-bit timing, faults and metadata lifecycle are all distinct; actual-divisor RX/TX core tests do not duplicate fast bridge timing | **Reduce parameterization** of full-length 784 request to one representativeP; use short odd lengths at others while retaining exact state/error/metadata checks. Keep at least one 784 input/output path and production100MHz divisor tests. Medium; count rollover andP-dependent masks need reviewed replacements |
| C19 — complementary cycle/transport/numerical evidence | `ModelTopTest`, `InferenceCyclesSpec`, `InputQuantizerSpec`, UART bridge | Reference agreement; exact counter lifecycle; real table→packer→large model boundary; byte-level errors/metadata; tiny FPGATop actual wiring | **Keep** these distinct contracts. Do not delete reset/counter transport checks because complete inference passes. High |
| C20 — no duplicate backend matrix | CI Verilator selection versus direct-sbt Treadle default and historical compatibility runs | `SimulationBackendSpec` native compile/context regression is uniquely Verilator; BlackBox production RAM requires native backend | **Keep** one native backend lane. Optional tiny portable Treadle compatibility smoke can be extended; no existing second backend job to remove. High |
| C21 — substantial workload overlap, distinct hardware configurations | Requantize20 configurations×200 random tensors, Tanh random scales, Linear random dimensions; main Conv/Linear P×geometry matrices | Requantize widths/scales, Tanh tables, Linear address widths and buffered row geometries do change RTL; not shape-only equivalents | **Reduce repetitions before geometry** only with deterministic ties/extremes/stride/cache/empty-lane examples retained. Exhaustive small input domains can be cheaper and more reliable than many tensors. Medium; benchmark compile versus simulation first |
| C22 — structural overlap, usually complementary | Activation-bank instance/row counts in memory and executor suites;18 Conv structural parameter variants | Primitive geometry versus actual model wiring, unique parameter storage and P-lane specialization | **Keep** small component and representative integrated structures; reduce repeated large cross-products only after matching invariant mapping. CHIRRTL/SV checks compile no C++, so lower priority than simulation duplication. Medium |

No whole suite was found safe to delete simply because a complete model covers its operator. The only exact cross-invocation numerical duplication identified is the paired chain source run; its source/provenance boundary still needs explicit replacement verification.

## D. Missing coverage and smallest useful additions

No failing hardware behavior was established by this static audit. Priorities describe the consequence of regressions in an insufficiently asserted contract. **High** items should accompany any related coverage reduction; medium/low items need not block unrelated runtime work.

| ID / priority | Unverified behavior and why it matters | Existing partial evidence | Smallest additional test / level |
| --- | --- | --- | --- |
| D1 — high | Optional dual-port activation mode is never selected for a full executor simulation in workflow; P4 dual only structural. A correct fabric alone does not prove scheduler/load/final gather and new Conv work with changed banking/port ownership. Negative dual addressing/write collisions are not deliberately triggered | P=2/P8 dual fabric four behavior families; P=2/4/8 structural Conv; all ordinary executor simulations default false | Add **one tiny two-stage executor at P4 dual=true**, e.g. odd5→3 Conv output channels or short Conv→Linear with partial packets, held final output and two requests; observe stageFinished implies drained/committed. At component level extend existing representative fabric behavior/invalid families toP4 dual; include same physical bank/different port plus same-port conflict and duplicate address rejection. Integration + unit; no broad dual×all-model matrix |
| D2 — high | Buffered Conv’s per-lane `accepted` mask must prevent a fast recipient accepting one tap twice while another stalls; tap/group/position/parameter response must remain aligned. Legacy parameter RR stress proves a different handshake | Raw buffered stage holds the whole write packet; internal StreamChecks; legacy feeder independent consumers | Small `BufferedConvStage` harness at P4,OC5,K2 with **deliberately skewed lane-result readiness** (observe/instrument test-only lane queue boundary without changing production); scoreboard every laneInput/tap and raw channel result, prove skew occurs, stable held tap/metadata, no duplicate tap, final group masks and reset during skew. Integration focused on current path; do not prescribe a new production abstraction |
| D3 — high | Row-cache eviction/reuse across several vertical output positions, strides larger than kernel and padding should be checked with raw unsaturated outputs and expected physical refills. Main tailed tests exercise these but can hide tap/row mistakes | C0/C5/C6 final values; raw delayed testH3/K2 has limited row lifetime and no-repeat/read-all assertion | One tiny `BufferedConvControl`/storage harness or raw stage, e.g.IC2,OC5,H5,W5,K2,stride1, then a second geometry stride3/pad1; independent row/tap oracle; assert each **needed** row fetched once, unused skipped rows not required, correct reuse/eviction and snapshot replay. Unit/integration, not a new model-size benchmark |
| D4 — high | Softmax maxima/sum/group indexing for a non-final axis, scalar fallback with nonuniform logits, and reset during max/exp/divide/output. Wrong grouping can normalize unrelated channels; stale state can survive a new request | SoftmaxTest1D; planner axes without hardware; MemoryHandlerOperatorsSpec equal logits at P=1/2/4; CI chain1D; divider reset alone | One2×3 tensor axis0 through real scalar traversal with distinct signed logits, repeated after partial max/exp and divide reset; independent per-group integer oracle. One shortP4 isolated Softmax fallback with same tensor, held output and partial final packet. Unit/integration; no large network |
| D5 — high | Explicit transition from **buffered Conv** to a different stored head while final destination writes/old responses are delayed; new stage must not start or switch owners early. Fixed-delay aborts do not prove specific states reached | Fabric’s exact held-read fence; generic banked pool/elementwise stage metrics; full chain numerical results; raw Conv drained test | Tiny Conv→MaxPool or Conv→Linear integrationP=2/4 with test-only probes of selectedDrained/commit/status. Hold a final commit/read response, assert zero next-stage launches and unchanged source, release, assert exactly one finish/swap, then reset at observed transition and reload. Integration. Retain current production commit assertions |
| D6 — medium | High-P behavior beyond8 is not simulated, and 32 is not structurally checked in committed suites; misleading support assumptions risk illegal empty partitions/address widths | P16 bank/executor structures; P8 many functional suites; external historical P16/P32 logs are not registered tests | IfP16 remains an intended elaboration-only target, state that limit and retain structures. If functional support is claimed, add **one capacity<P odd-length identity/Linear caseP16** with masks/last and reset. AddP32 CHIRRTL capacity/empty-bank check only if claimed by support policy. Keep broad high-P stress extended and physical validation separate |
| D7 — medium | Loader/planner fail-fast contracts and shape normalization lack focused negative Scala tests: unsupported op/attributes, batch>1, branch/disconnected chain, reshape-1/zero/product, Flatten axis, missing/bad HEX/type metadata | ModelLoaderTest only nonempty/parameter sizes; planner tail rejection; actual positive extraction; Python tests cover upstream validation | Table-driven **host-only** temporary JSON/parameter tests for public loader/inference/planner exceptions and supported normalization; assert relevant reason, no DUT construction. Include unordered but resolvable chain positive case. Unit host; do not add unsupported hardware |
| D8 — medium | Large depth chunking tested at 8 bits, but32-bit test is single bank. New lane feeders are only tiny and do not cross4096-word lane-local boundary | ParameterMemorySpec all chunk boundaries at 8-bit; scalar trace reads; Linear/Conv structure capacity | Add32-bit 4097-depth primitive boundary case; for one actual lane feederP2 with enough local parameters to cross4096, **sample only boundary work** using controlled traversal, exact enable/one-cycle response. Keep host reconstruction at full production depths; benchmark before replacing huge hardware tests. Unit/integration |
| D9 — medium | Logged cycle numbers are not an expected throughput assertion for current buffered Conv/Linear. Functional regression can pass while adding bubbles or losing reuse | ConvThroughputSpec exact scalar tap cadence; divider/Requantize cycle contracts; Linear benchmark logical work/read savings; ModelTop counter semantics | Add one small buffered Conv fixture with explicit algorithmic counts (needed row reads, accepted taps, outputs) and a justified upper cycle bound; preserve numeric output. Record current matched P=1/P=2/P4 baseline **before** choosing a strict budget. Integration; not a claim buffered Conv must packet historical direct-window cycles |
| D10 — medium | Replacement for long shape-only random tests must retain explicit signed boundaries and stream protocol, especially MaxPool held result/reset and ReLUzero | Random standalone tests; Tanh exhaustive one table; signed padding integration and generic stage stalls | In one existing compiled scalar DUT per operator: deterministic min,-1,0,1,max; for Tanh one centered table exhaustive256; for MaxPool two tiny reduction groups, hold first result, reset mid-next group and rerun. Unit; accompanies consolidation rather than growing a parallel random suite |
| D11 — medium | Constant-construction tie semantics/precision limits across Scala Math.round, Long shifts and NumPy ties-even can produce disagreement even when runtime rounding is correct | Requantize rational tests validate runtime math; defaultF32/F24 external cohorts; reviewed Softmax approximation fixture | Tiny **host-only** fixed-point-constant policy cases at exact half constants and supported precision edges, plus one small independent-vector hardware conversion if required. Decide supported precision/tie policy first; do not “fix” reference outputs or allow tolerance during audit. Unit host |
| D12 — medium/low | Scalar operators generally see laneValid=true only; Requantize captures/propagates lane metadata through two elastic slots, but invalid scalar lane packets are not directly checked | Parallel partial final masks and inactive fabric lanes; two-slot Requantize all-active contract | If valid=true/laneValid=false is legal at this interface, one two-slot Requantize sequence alternating masks including held final metadata/reset. Otherwise document/assert rejection at producer boundary. Unit; do not invent acceptance of illegal tensor input masks |
| D13 — low | Some “empty lanes/no speculative stages” titles are stronger than their assertions | SingletonP4 output/cumulative metrics; structural lane count; view-only numeric gather | Add per-empty-lane input/output count=0 to existing singleton case; stageStarted/stageFinished count=0 to existing banked view-only case. No new compilation needed if implemented later |
| D14 — low | Raw input ModelTop integration exercises only one of three exported classifier architectures, though all three LUTs are exhaustively checked | Three calibrated-export LUT cases; P=1/2/4 full tensor for first; Python model/export tests | If model-specific raw boundary correctness is a requirement, use a **small representative** second architecture at P1 or justify Python LUT+generic packer evidence. Do not add3 classifiers×all P blindly; remaining confidence is generic composition, not current end-to-end evidence for every classifier |

True dual-port cross-port same-address writes and mixed read/write collisions are **excluded by the RAM owner’s contract**. Recommended tests must assert that the owner prevents illegal access; they must not demand a particular value for vendor-undefined collisions. Simulations also cannot replace the physical clock/reset/pin/CDC constraints and routed timing evidence.

## E. CI execution and compilation analysis

### E1. What actually runs

The current [workflow](../.github/workflows/tests.yml) has no declarative P/backend matrix. `fixtures` runs once, then `scala` and `models` run on separate Ubuntu24.04 machines; Python regression is independent. Within `scala`, the 44 reviewed suites execute serially. Within `models`, five `ci.run_scala model` invocations execute serially:

| Model / source / P | Suites / cases (current source) | Numerical simulations | Purpose |
| --- | ---: | ---: | --- |
| chain / integer /1 | 3 /13 | 11 nodes +1 whole model | Scalar raw intermediate and end-to-end reference |
| chain / integer /2 | 3 /13 | 11 nodes +1 whole model | Banked scalar lanes, partial masks, fallback |
| chain / integer /4 | 3 /13 | 11 nodes +1 whole model | Wider banks/lanes and empty assignments |
| chain / ONNX /1 | 3 /13 | 11 nodes +1 whole model | Distinct source/provenance route, same numerical stimuli/results for this fixture |
| Softmax / integer /1 | 3 /3 | 1 node +1 whole model | Reviewed non-dyadic reciprocal approximation, exact integer hardware |
| Total model job | 15 /55 | **50 DUT builds** | Two vectors/build, not one build/vector |

The unit selection statically contains 31 host/structure-only cases and 390 simulation-bearing cases. Internal loops add21 further DUT constructions: +5 `MemoryHandlerOperatorsSpec`, +5 spaced-Linear `TensorViewSpec`, +6 three-kind `ParallelExecutionSpec`, +4 malformed-output `TensorUartBridgeSpec`, +1 stored-Linear reset case. Thus **411 unit DUT construction attempts**, or **461 including the model job**, are implied by current source if all cases complete. Expected assertion-failure tests still construct simulators. Counts do not imply461 identical RTLs,461 concurrently resident processes or461 retained directories; several internal builds replace a test’s existing directory. This is not new runtime discovery.

`ci.run_scala` launches `sbt ciDiscover`, checks compiled `Test / definedTests` against `scala-suites.json`, then launches one sbt command session queuing `testOnly suite`/`ciCompleteSuite suite` pairs. `Test / fork=true` means a fresh4GiB test JVM **per suite**, not per test case. There are44 unit forks,15 model forks, and two sbt startups per runner invocation: **12 sbt startups total across six invocations**, with 59 test-JVM lifetimes. `Test / parallelExecution=false` and exclusive-checkout lock/Make serialization are deliberate safety controls. No duplicate operator wildcard job exists in this workflow.

Discovery normally compiles Scala only as required by incremental sbt. Repeated sbt startup/discovery, fixture/model loading, XML/report checks and fork initialization still cost time, but **do not mean the whole Scala source tree recompiles59 times**. Check compiler log events before attributing time to source compilation. No `clean`/`coverage` target is used by this workflow.

### Local Make/sbt entry points are not the complete CI suite

| Entry point | Actual scope / relevant cost |
| --- | --- |
| `sbt test` | All discovered suites with current properties; artifact-dependent suites need matching prepared cohorts. Direct helper default is Treadle; forced-native exceptions remain |
| `make test-operators` | `testOnly operators.*`, includes `operators.common.*`; does not cover controller/memory/generator/top/FPGA/testutil suites; Verilator and verification enabled by Make |
| `make test-model` / `test-nodes` | One selected suite each, existing artifacts/cohorts; `DUALPORT=true/P=1` guarded; do not retrain |
| `make test` / `test-single` / `verify` | Reference preparation, then whole model and nodes. Normal preparation retrains/extracts unless explicitly configured prepare-only; this is not CI’s synthetic-fixture workflow |
| `make test-all` / `MODEL=all` | Operators once, then preparation/model/nodes for five configured training names, not all 47 Scala suites. Model data/weights change across models, so these native builds are not duplicates just because same class runs |
| `make all` | `train-onnx` then `test`, which may repeat preparation; avoid using its time as a Scala-only benchmark |
| `make coverage` | `coverageTest` alias does `clean;coverage;test;coverageReport;coverageOff` with sbt-scoverage2.0.12; deliberately recompiles instrumented sources, absent from current GitHub workflow |

Root Make serializes explicit test goals under `make -j`; `training/Makefile` and `extract/Makefile` own model preparation, and `vivado/targets.mk`/`vivado/config.mk` own separate physical recipes. None adds a hidden Scala regression job to `.github/workflows/tests.yml`. Root Make orchestration has useful focused targets, but the reviewed `ci.run_scala` discovery/inventory path is the complete non-model regression selection.

### E2. Measured existing evidence, with limits

Local evidence: `build/ci-disk-validation/after/*/reports/TEST-*.xml`, `unit.log`, five model logs, `summary.json` and `disk-usage.jsonl`, described in [CI local disk measurements](ci.md#local-disk-measurements-2026-10-28). These are ARM64 macOS/Apple Clang21/Java17/Verilator5.044 measurements from **October28**, not GitHub Ubuntu measurements. They contain399 non-model cases, not today’s421: dispatcher7→10, bank-memory38→49 and Conv38→46 account for the22 new cases. Conv’s behavior label is still “output-window partitioned” in those logs; current source is “buffered output-channel.” Current Conv timings must be remeasured; do not assign old per-case costs to C5/C6, buffered execution or new dual mode.

JUnit `time` is the recorded sum of case durations including hardware generation/compilation/test-body activity; it is **not actual clocked simulation time**. Per-invocation snapshot elapsed excludes initial discovery/startup preceding its first snapshot. Sum of all suite times is useful aggregate work, not workflow wall time because jobs run concurrently.

| Historical local group | Cases then | Recorded suite/case seconds | Interpretation |
| --- | ---: | ---: | --- |
| `model.ParallelExecutionSpec` |32|497.726|Largest recorded unit group; manyP variants, multiple model builds and structures |
| `model.ParallelConvSpec` |38|431.529|Earlier direct-window architecture; not current buffered cost |
| `model.ParallelLinearSpec` |31|333.195|Raw feeders, K/N/P model matrix, metrics and delayed-stage stress |
| `memory.BankedActivationMemorySpec` |38|282.919|Earlier configuration set; today adds dual mode/structures |
| `fpga.TensorUartBridgeSpec` |15|236.304|Long per-bit transport checks and repeated native builds |
| `operators.RequantizeTest` |27|197.408|20 specialized builds and 200 tensors/config; signed boundary contracts |
| `fpga.InputQuantizerSpec` |6|133.842|Python exports + table/native model builds and full-tensor inference |
| `top.InferenceCyclesSpec` |15|117.507|Counter reset/stall lifecycle and real wrapper transport |
| `model.MemoryHandlerOperatorsSpec` |1|111.865|**Six** hardware simulations inside one case |
| `model.TensorViewSpec` |6|108.210|One case alone contains six model simulations |
| `controller.LaneTraversalSpec` |16|98.097|P×geometry with address/metadata oracle |
| `operators.ParameterAddressSpec` |15|92.620|Fine-grained cycle/parameter-contract verification |
| `operators.ReLUTest` |10|90.794|All ten builds instantiate the same 32-bit core |
| `operators.SoftmaxTest` |10|83.092|One-dimensional repeated-pass/divider integration |
| `operators.LinearTest` |10|70.361|Distinct K/N arithmetic/address geometries |
| `operators.TanhTest` |11|69.932|Includes identical LUT rebuilds |
| `operators.ReshapeTest` |11|64.407|All eleven builds instantiate same 8-bit identity core |
| `operators.FlattenTest` |10|59.651|All ten builds instantiate same 8-bit identity core |
| `memory.ParameterMemorySpec` |6|51.197|Deep ROM cases **not** among largest historical groups |
| All44 historical unit suites |399|**3685.431 (61.42min)**|Snapshot start→end3723.882s (62.06min); excludes earlier discovery |
| chain integerP1, all 3 model suites |13|102.257|Snapshots109.538s |
| chain integerP2 |13|156.948|Snapshots163.070s |
| chain integerP4 |13|270.191|Snapshots276.977s |
| chain ONNXP1 |13|62.612|Snapshots69.442s; same numerical work, differing cache/order environment |
| Softmax integerP1 |3|15.212|Snapshots21.259s |
| All5 historical model invocations |55|**607.220 (10.12min)**|Snapshot intervals sum 640.286s; exclude per-invocation discovery/startup |

Three parallel executor suites alone sum 1262.450s (21.04min), about 34% of the historical unit case total. This identifies a useful benchmarking target, not a justification to remove their distinct protocol checks.

Two individual measurements support the shape-only finding: in the retained ReLU XML, the5408-element×24 case took **35.629s**; the other nine cases ranged **5.057–13.079s**. Flatten/Reshape cases after the first mostly took roughly5–6s apiece despite tiny stimulus and identity hardware. These are total case durations, not isolated compile timings or guaranteed savings. Their combined historical totals are **214.852s (3.58min)**; any proposed savings are smaller than this observed combined cost and must be measured on the revised suite.

The source-duplicated ONNX chain invocation consumed62.612s of local case time, including 54.429s for its duplicate11-node suite. A read-only comparison during this audit found all 48 current local chain HEX files (model plus node inputs/outputs) byte-identical between integer and ONNX directories; this did not regenerate or validate trust in those files. Exact costs on Ubuntu/current buffered Conv are unknown. The model job’s raw XML must be read from per-invocation archived directories: `target/test-reports` is emptied at every completion and does not preserve the full workflow’s totals.

A separate measured phase breakdown exists in [Verilator compilation measurements](verilator-compilation.md), October27, saved `simple_mnist_int8` P1, no VCD, same artifact identity, cold native objects/disabled compiler cache. Selected separate/split 5000/one-job medians were:

| Phase | Existing measured median seconds | What it does / caveat |
| --- | ---: | --- |
| Verilator translation |0.242|SystemVerilog→C++ generation |
| C++/PCH compiler interval union |9.238|Most of native build for **this one saved model**; not sum of concurrent CPU times |
| Link |0.082|Native executable/library linking |
| Entire native build |10.568|Includes Make/archive/gaps as well as above |
| Simulation context lifetime |3.853|Clocking, assertions, JVM/JNA interaction after construction, excludes native build/load |
| sbt invocation end-to-end |28.753|Includes source checking/startup/elaboration/FIRRTL/JNA and test activity; residual is not a separately measured elaboration value |

That benchmark’s sources mention the older two-case ModelTop suite, whereas today `ModelTopTest` has one reference/cycle case. Use it for compilation-phase evidence, not as proof today’s model suite retains old deterministic stress. Current focused reset/stall coverage is in the tests mapped in B. The earlier October18 [Scala investigation](archive/scala-test-investigation.md) also uses older counts/settings/architecture and is reliability history, not a current CI runtime baseline.

### E3. Runtime sources and resource constraints

| Phase / overhead | What current source establishes | Safe optimization direction |
| --- | --- | --- |
| Scala compilation | Incremental output under `target`; dependency downloads cached; fresh GitHub runners and two hardware jobs each need their own compile; six discovery invocations reload sbt | Measure actual `compiling N Scala sources` events. Consider one discovery plus a multi-selection runner session, retaining inventory checks. Do not count every fork as source recompilation |
| Chisel elaboration | Per `test(...)`, including same core with new shape/stall test names; structural loops also elaborate repeatedly | Share a DUT across schedules/lengths when constructor/constants identical; keep separate elaboration when P/scale/shape changes RTL |
| FIRRTL and SystemVerilog lowering | Repeated per uncached DUT, complex bank arbitration andP replicated lanes; S tests also cost lowering if emittingSV | Profile wall time at elaboration/lowering boundaries before reducing structures or assuming native C++ dominates everyP8 test |
| Verilator translation | Every uncached native build; effective source/function split 5000 | Preserve5000 and single-threaded model; there is no evidence lowering split threshold improves this workload |
| Native compilation/PCH/link | Independent C++ units forced by `VM_PARALLEL_BUILDS=1`; ChiselTest invokes `make -j availableProcessors`; fork JVM caps that to1; common runtime and two PCHs rebuilt for many DUTs | Avoid duplicate DUT construction. Do not change compiler jobs/splitting/aggregate mode to claim savings; cache experiments need identical RTL and safe path ownership |
| Simulation | Fine-grained per-cycle Scala poke/peek/assertions, VCD, many random tensor transfers; UART production TX bit asserts every clock; largerP has more lanes to inspect | Retain checks; reduce overlong stimulus with explicit boundaries and share schedules. Benchmark chunked waiting only where no observable event can be missed (as raw-input test already does) |
| Reference/preflight | Python strict validator hashes complete cohorts/counterparts; Node/Model suites each validate; `ci.check_references` called in fixture job, again in models step and per selection | Keep strict entry-point preflight and exact comparisons. Measure first; do not persist trust cache across mutated files to save an unmeasured small cost |
| Fixture preparation | Synthetic ONNX extraction/reference generation before jobs; InputQuantizerSpec additionally invokes Python QAT/calibration/export for three classifiers once in suite | Cache/reuse only immutable, identity-bound prepared fixtures; do not retrain or modify reference vectors. This is setup cost, not hardware simulation |
| Fork initialization |59 suite JVMs bound native library lifetime and allow safe post-exit cleanup; first case often includes class/JIT/JNA initialization | Benchmark isolated small host suites grouped only if cleanup/report ownership and PRNG determinism retained. Removing fork isolation blindly risks resource lifetime regressions |
| Cleanup/storage | `ciCompleteSuite` validates nonempty exact reports, archives XML, samples disk, deletes simulator roots only after successful JVM exit; failed queue abort preserves evidence; background disk sample 30s | Keep automatic cleanup/failure retention. No-op Make on retained objects is not a repeated-test benchmark; cleanup is not the original cause of uncached recompilation |
| Tool setup/dependencies |Verilator installation cached; cache miss builds tool with 2 jobs (different from one-job simulator builds). Python/sbt installation and native apt work occur on each runner; setup Python oracle requirements include PyTorch/torchvision | Measure job-step setup separately from test runtime. Tool install/compiler package/cache changes need their own review, not hidden test disabling |

No current test enables ChiselTest’s opt-in compiled simulation cache. The tool’s normal native-build path recreates object directories, so hardware equality does **not** cause automatic simulator reuse. Many tests already correctly reuse a single build for multiple vectors/inferences (`LinearTest`10, most integrations2, node/model2, parameter trace schedules). Do not turn those inner loops into separate tests that rebuild.

Keep all four requested safeguards: **separate C++ compilation, split 5000, compiler jobs 1, completed-suite artifact cleanup**. `--threads1` plus the forced context header are also necessary: historical idle context pools exhausted native threads even when Scala suites were serialized. `--build-jobs` alone does not control ChiselTest0.6.2’s external Make invocation. `-XX:ActiveProcessorCount=1` also limits JVM CPU visibility, so complex lowering may slow independently of native simulation; this is a hypothesis to profile, not a reason to raise jobs.

Existing local resource evidence: retired unit suite footprints sum **13.17GiB**, **12.02GiB (91%)** in 742 PCH files; those are summed completed footprints, not a simultaneous peak. Actual sampled simulator-output peak was **1443.4MiB** in the old ParallelConv suite. Completed cleanup returned simulator roots to zero at 59 successful boundaries. These do not include all JVM RSS/compiler caches/tool setup and do not establish current Linux memory/disk headroom. The one-job selected saved-model benchmark had sampled native-build peak234.5MiB versus403.4MiB at two jobs; retain one-job policy. Ignored build evidence is local and may not exist in other checkouts; the cited tracked docs preserve context, and this report records the pertinent numbers.

### E4. Serialization, duplicate jobs and the 90-minute question

Current suite execution is serial **within each job**, deliberately avoiding shared simulator paths, seeded random state and RAM/disk accumulation. Jobs `scala` and `models` already execute independently, so there is no single workflow-wide serial chain of all Scala work. Fixture preparation precedes both. Python and fixtures each have their own overhead; summing billed runner minutes is not elapsed time. PR updates cancel old workflow runs; main pushes are not cancelled.

There is no current complete-unit suite repeated at P=1/P=2/P4 or Treadle/Verilator in separate jobs. The P matrix is internal to unit suites, with a separate explicit model-only matrix; most repeated P cases represent real different hardware. Exact cross-source model duplication is C13. Model and unit jobs do overlap supported operator behavior, but generally verify different harness/provenance/execution boundaries. No evidence establishes identical large full-network hardware being compiled once per vector; it is compiled once per test/DUT and reused for its vectors.

The retained unit baseline already requires about 62min locally before startup. Today adds 22 cases, new optional dual structures/behavior and a different buffered Conv architecture; test native builds remain roughly proportional to simulation-bearing cases, and new highP lowering may be costly. Together with one-job cold compilation, JVM/setup time, long transport loops and repeated builds, these are credible contributors to the reported duration. **They do not quantitatively explain the exact hosted over90min observation** without matching job/attempt logs. A disk-full failure/retry can inflate aggregate CI cost; automatic cleanup addresses disk capacity, not inherent build count. Do not identify memory/thread failures from older reports as a current failure without current evidence.

Safe wall-time concurrency candidate: two **separate GitHub runners/checkouts**, each serial, partitioning the expensive unit suite set with union/exclusivity discovery guards. Preserve per-runner one compiler job and cleanup, and ensure no shared mutable fixture tree. This reduces a long job’s critical path while adding setup/Scala compilation and potentially increasing billed work. It does not reduce the total verification effort; prioritize deduplication first. No `Test / parallelExecution=true`, `make -j` in a shared checkout, all-P job explosion, or aggressive native parallelism is recommended. A larger single suite still determines its own peak storage; splitting cases for disk reasons may trade lower peak for extra forks, so measure.

### E5. Minimum additional measurement before implementation claims

Use a **matching current commit** hosted successful run’s uploaded `build/ci-results`, JUnit, job step timestamps and disk JSON. Record P/dual/F/verification/profiling/backend/tool/cache policies with the revision. Reconcile all 421 non-model cases and 55 model case executions and every expanded node; old 399-count logs cannot certify current coverage.

A future bounded benchmark can select only ReLU/Flatten/Reshape and the same-P/pool executor pair, with existing fixtures, one process and one compiler job. Capture separate intervals for Scala compile, Chisel/FIRRTL, Verilator, C++/PCH/link, context simulation, forks and cleanup, with sampled RAM/disk. Compare cold native objects under the same compiler-cache policy and equal assertion/transaction logs. Larger all-suite timing is not necessary to first validate a same-DUT consolidation; any full-regression validation belongs to the later authorized implementation task.

## F. Proposed optimized verification matrix

This is a **reviewable future structure**, not a modified workflow. Begin with consolidations preserving every stimulus/assertion; only then consider moving size/scale repetitions. Keep the current CI suite inventory exact and nonempty until a reviewed runner design replaces its unit/model partition. If tiers split a ScalaTest suite, runner tagging/discovery must still account for every case and prohibit accidental drops/skips; today `check_reports` guards suite counts, not a reviewed case-name set for every non-node family.

| Tier / trigger | Proposed required selections/configurations | Confidence retained / cost tradeoff |
| --- | --- | --- |
| Fast host + small unit, **every PR** | All `SchedulingPlanSpec` and `ReferenceSourceSpec`; loader once per fixture + D7 negatives; backend native probe; transfer watchdogs. One compiled ReLU32, Flatten8, Reshape8 per class with short deterministic and stalled streams; representative Tanh LUTs with 256-entry checks; signed MAC widths; all meaningful Requantize precision/zp/elastic cases; divider representative widths with exhaustive8/5 retained initially | Removes shape-only recompiles, not operator contracts. No blanket Treadle migration: native RAM/infrastructure paths retained. PR unit core data, rounding, reset, masks, stable payload remain explicitly asserted |
| Small memory/control, **every PR** | TensorMemory all 3 cases; MemoryHandler and direct-reader schedules; shared WindowControl, physical layouts, LayerMemory; pool controller small geometry set + at least one production-size counter rollover; LaneTraversal corner cases at P=1/2/4 plus representativeP8; banked fabric SP P=1/2/4/8 and dual P=2/P=4/P8 relevant legal/negative triggers; dispatcher reservation/reset/independent delivery P=1/2/4/8 | Preserve same-bank conflicts, younger-bank progress, dual halves, exact commit fencing, queue reset and partial capacity; merge compatible schedules per build before reducing combinations. Retain large pool geometry checks until smaller cases prove equivalent counter boundaries |
| Subsystem integration, **every PR** | Sequential stage Conv/ordered-round/reset tests; Shared/StoredConv; view/compaction paths at P=1/2/4 plusP8 representative; ParallelExecution same DUT runs both stalled/unstalled schedules forP=1/2/4/8; Linear raw feeder/delayed stage and small K/N matrix inclN<P; buffered Conv C0–C6 initially all P plus D2/D3/D5; short multidimensional Softmax + banked fallback D4; D1 dualP4 full executor | First phase retains complete currentP8 functional scope and seven buffered Conv geometries. Replaces obsolete direct-window required stress with actual current path. Small exact raw oracles isolate arithmetic/control without compiling whole networks |
| Transport/counter integration, **every PR** | Uart production100MHz RX/TX, short-start and error/refill/reset; retained50MHz standalone core receive if still public supported module. Bridge short odd-length full/partial requests at P=1/2/4, all current fault/reset/metadata cases, one 784-input and one 784-output path. InputQuantizer three full LUTs plus first full raw tensor model at P=1/2/4; inference-cycle lifecycleP=1/2/4 and tinyFPGATop raw/prequantized paths | Preserves production divisor and exact bytes/metadata, state resets and mode wiring. Only repetitive long-length×P dimension reduced after same rollover/last conditions covered. Full raw3-architecture expansion is not assumed necessary |
| Model/reference, **every PR** | `ci_chain_int8`: loader once, **all 11 integer node cases at P=1/2/4**, complete ModelTop at P=1/2/4, two vectors/build. Validate/decode integer AND ONNX cohorts; use **one P1 DUT** to check the shared exact final expectations and source routing. `ci_softmax_int8`: loader once, integer node+modelP1 and exact both-source reviewed software difference policy | Retains raw intermediate and complete graph confidence at every production lane count. Removes only same-source-equivalent P1 rebuilds; ONNX semantic/provenance route still tested. Zero tolerance and complete node vector presence remain required |
| Structural, **every PR**, small emitted designs | Current bank geometry/storage counts including dual P=2/4/8 and scalarP16; one actual Conv and Linear integrated parameter-capacity structure per representativeP/empty-assignment condition; verification/profiling state toggle; D6P32 only if support declared | No native compile; keep checks proving no storage replication and no runtime div/rem. Structure does not establish functional high-P execution or FPGA physical support |
| Extended, **scheduled/manual and required for matching subsystem changes** | After replacements reviewed: surplus random scales/shapes/repetitions; full-depth 466944/715008 **hardware** ROM sweeps (host reconstruction remains PR); larger K63/N32 and Conv3/8/9/11 metrics if smaller PR tests now assert work/reuse; broaderP8 cross-products if later approved; highP16/32 behavior only per declared support | Detection of large depth/mux/counter and rarely sampled scale regressions becomes delayed for unrelated PRs. Mitigate with boundary PR tests, exact full-depth host partitions, change-triggered extended gate and scheduled run ownership. Do not describe these moves as coverage-neutral or disable because slow |

Initially keep expensive Linear/Conv “benchmark” fixtures on PR: they assert numerical results and, for Linear, reduced physical activation reads, even if performance values are merely logged. Moving them requires a smaller replacement for those assertions, not renaming them benchmarks. Likewise keeping P16 structural coverage while calling all P supported would weaken the stated guarantee; report actual support tiers.

An optional second serial unit runner can separate memory/control/transport from operator/generator integrations after measured timing balances them. Required union must equal the reviewed suite/case set exactly, failure uploads must be isolated per runner, and both retain bounded compilation/cleanup. This improves latency, not necessarily total cost. Do not combine sharding with simultaneous increases in compiler jobs.

## G. Prioritized optimization plan

Runtime reduction below is expressed as **build counts or measured historical group exposure**, not invented future minute savings. Some benefits combine; do not add all row values as independent savings.

| Priority | Proposed change, with prerequisite | Expected runtime effect / evidence | Coverage risk | Complexity / maintenance effect |
| --- | --- | --- | --- | --- |
| 1 | Capture current hosted per-case/phase evidence, current 421/55 count reconciliation, supported-path ownership | Establish true critical path and costs. Existing local 399 baseline is useful but stale for buffered Conv/dual mode. No speedup claim | None; read-only | Low; one maintained timing summary avoids optimizing wrong phase |
| 2 | C1/C2 same-core ReLU/Flatten/Reshape consolidation, explicit boundary/stall replacement | **31→3 native builds (28 fewer)**; historical214.852s combined case time is cost exposure, not recoverable savings. ReLU long stimulus35.629s suggests simulation savings too | Low if every boundary/property remains; shape inference kept in planner | Low/medium; removes misleading shape-as-RTL parameterization |
| 3 | C5 both schedules in one P/pool executor build | **16→8 builds (8 fewer)** with original full-rate/stall/metric assertions. Historical ParallelExecution group497.726s, only part affected | Low; reset/reconfigure must not mask between-run state bugs, preserve consecutive inference | Medium; clearer shared scenario driver and fewer generated artifacts |
| 4 | C13 share source-equivalent P1 chain simulation and avoid duplicate loader/node execution | **12 fewer native builds** if one P1 chain source run replaces both (retain both-source preflight/decode). Historical ONNX invocation62.612s case time | Low/medium; explicit Scala selected-source path/manifest checks must replace second invocation | Medium; keeps exact provenance and numerical policies visible |
| 5 | D1/D2/D3/D4/D5 focused new coverage; C6 retire old required Conv RR stress after support decision | Remove **3 obsolete-path native builds**, add small current-path tests; net runtime unknown and may rise. Improves confidence in recent architecture | Low confidence risk only after actual replacements; dropping before replacement risks handshake regression | Medium; removes historical architecture confusion, closes important gaps |
| 6 | C3/C4/C7 consolidation of identical LUT/quantizer/MAC DUT schedules; C8/C9 compatible harness schedules | Tanh2, quantizer1, MAC4 and possibly Conv/read2 fewer builds, with original stimuli preserved. Benchmark actual savings; suite forks may also shrink | Low/medium; reset harness mirror/done correctly; preserve last-boundary and golden trace assertions | Low/medium; fewer tiny test rebuilds, clearer contract grouping |
| 7 | Keep VCD opt-in/failure reproduction for numerical/random tests after confirming no assertions use it | Existing local waveform footprint only 0.04GiB; **not** principal disk bottleneck; runtime unmeasured. Avoid tracing every native attempt by habit, but many tests already do not trace | Low for assertions; reduced immediate failure waveforms, require deterministic replay/config record | Low; consistent tracing policy; native probe flags/PCH unaffected |
| 8 | C18 shorter odd-length transport×P sweeps, one full784 input/output; preserve all errors/metadata and production divider cases | Historical bridge236.304s; recoverable fraction unknown; per-bit loops may be simulation-dominated | Medium: length rollover and transport timing must retain explicit assertions at representative sizes | Medium; short focused protocol fixtures easier to debug |
| 9 | Reduce random tensor repetitions/geometry cross-products selectively after phase measurements and D10/D11 | Requantize197.408s historical total; some scale/widths genuinely change RTL; reducing200 repetitions saves simulation, not compile. Geometry pruning removes compile at greater coverage risk | Medium; preserve deterministic ties/clamps/extremes and all unique cache/layout conditions | Medium; local per-test seeded/configured samples improve reproducibility |
| 10 | C12/C21 extended full-size ROM/throughput/random workloads, only with smaller PR substitutes and change-required extended gate | Historical parameter suite51.197s, lower priority than recompiles. Moving expensive groups lowers PR time, **not full-regression work** | Medium/high if substitutes/gating absent; delayed large-depth/highP bug detection explicit | Medium; maintain two-tier ownership and report completeness |
| 11 | Batch discovery/config selection and consider grouping tiny host suites, while preserving fresh native-suite forks and post-exit cleanup |12 sbt startups/59 suite forks currently; exact share of runtime unmeasured. Expect setup reduction, not source compilation59× | Medium if reporting, mutable PRNG or artifact cleanup lifetime changes | Medium/high runner work; preserve fail-fast and exact suite/node/case accounting |
| 12 | If latency target still missed, two isolated serial unit runners with measured balanced shards | Reduces longest job wall time; repeats environment setup/Scala compile and can increase billed minutes. No predicted percentage without hosted timings | Low only with exact union/exclusivity guards; each runner must retain capacity/failure evidence | Medium; avoid shared checkout concurrency; resource safeguards unchanged |

An initial conservative implementation can remove **at least 48 repeated native constructions** through priorities2–4 (28+8+12) while preserving every P and both stimulus schedules/reference sources, before considering obsolete-path removal or any extended-tier move. This is a static opportunity count, **not a 48-build measured speedup** or a claim that all 48 build times are equal. It also leaves all currently unique address, memory, reset, numerical and integration assertions in ordinary CI.

Review recommendations against this matrix before changing tests. Later implementation acceptance should require complete current suite/case accounting, exact node/vector checks, unchanged reference identities, original protocol/traffic expectations for retained fixtures, and measured one-job cold-build time/RAM/disk. This audit stops at the report; no recommendation has been implemented.
