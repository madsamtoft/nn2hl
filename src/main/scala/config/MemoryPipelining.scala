package config

/** Structural estimates, not predictions of physical slack. Version whenever
  * selection rules or transaction boundaries change. Each supported boundary
  * has an explicit reservation/commit protocol; this is not arbitrary retiming.
  */
object MemoryPipelining {
  val version = 29
  case class ArchitecturalPlan(fabricWriteDepth: Int, controlGroupSize: Int) {
    def writeCapacity: Int = if (fabricWriteDepth > 0) 2 else 0
    def controlLatency: Int = if (controlGroupSize > 0) 1 else 0
    def metadata: String =
      s"""{"fabric_write_latency":$fabricWriteDepth,"fabric_write_capacity":$writeCapacity,"registered_write_admission":${writeCapacity > 0},"control_group_size":$controlGroupSize,"local_control_latency":$controlLatency}"""
  }
  def architecturalPlan(enable: Boolean, lanes: Int, instances: Seq[Int]): ArchitecturalPlan = {
    require(lanes > 0 && instances.forall(_ > 0))
    val selected = enable && lanes >= 16 && instances.nonEmpty
    ArchitecturalPlan(if (selected) 1 else 0,
      if (selected && instances.exists(_ > 8)) 8 else 0)
  }
  // Split the measured operand-FIFO read -> Add arithmetic path when the
  // aggregate paired-input width reaches the replicated INT8 P16 footprint.
  val AddOperandBitsBudget = 256L
  case class AddOperandPlan(registered: Boolean, instances: Int, primaryWidth: Int, skipWidth: Int) {
    def latency: Int = if (registered) 1 else 0
    def metadata: String = {
      val boundaries = if (registered) "[\"paired-add-operands\"]" else "[]"
      s"""{"scalar_instances":$instances,"primary_width":$primaryWidth,"skip_width":$skipWidth,"aggregate_input_bits":${instances.toLong * (primaryWidth + skipWidth)},"boundaries":$boundaries,"additional_latency":$latency}"""
    }
  }
  def addOperandPlan(enable: Boolean, instances: Int, primaryWidth: Int, skipWidth: Int): AddOperandPlan = {
    require(instances > 0 && primaryWidth > 0 && skipWidth > 0)
    AddOperandPlan(enable && instances > 1 &&
      instances.toLong * (primaryWidth + skipWidth) >= AddOperandBitsBudget,
      instances, primaryWidth, skipWidth)
  }
  // Current mapping spends 48 DSPs on replicated result addresses. Keep this
  // non-arithmetic delivery calculation in logic under timing-oriented mode;
  // actual LUT/packing/routing tradeoffs still require physical evaluation.
  val LogicConvResultAddresses = true
  // The measured wide snapshot enable network is split into local commands.
  // Bound each command to 16 taps (128 data bits for INT8), independently of P.
  val SnapshotCommandTaps = 16
  val SnapshotPipelineBits = 128L
  // The measured P16 tap-selector -> DSP path has 11 ns of routing. Cut the
  // shared selector once both its storage and replicated delivery reach these
  // budgets; include the 16 x INT8 equality case. These are structural budgets,
  // not predictions of slack, and do not select by model or layer number.
  val ReplaySelectionBits = 128L
  val ReplayBroadcastBits = 128L
  // The routed traversal -> needed path also fails at 480 terms. Reuse the
  // reserved request payload as a conservative range/padding initialization
  // cut; this structural budget does not guarantee routed timing.
  val ReadInitializationTermsBudget = 480L // Was 512L
  case class ReplayPlan(registered: Boolean, instances: Int, taps: Int, dataWidth: Int, registerParameters: Boolean, registerSnapshot: Boolean) {
    def latency: Int = if (registered) 1 else 0
    def metadata: String = {
      val boundaries = if (registered) "[\"conv-replay\"]" else "[]"
      s"""{"scalar_instances":$instances,"taps":$taps,"data_width":$dataWidth,"snapshot_bits":${taps.toLong * dataWidth},"broadcast_bits":${instances.toLong * dataWidth},"boundaries":$boundaries,"additional_latency":$latency,"capacity":${if (registered) 2 else 0},"registered_ready":$registered,"parameter_response_latency":${if (registerParameters) 1 else 0},"snapshot_commit_latency":${if (registerSnapshot) 1 else 0}}"""
    }
  }
  def replayPlan(enable: Boolean, instances: Int, taps: Int, dataWidth: Int): ReplayPlan = {
    require(instances > 0 && taps > 0 && dataWidth > 0)
    ReplayPlan(enable && instances > 1 && instances.toLong * dataWidth >= ReplayBroadcastBits &&
      taps.toLong * dataWidth >= ReplaySelectionBits, instances, taps, dataWidth,
      registerParameters = enable, registerSnapshot = enable && taps.toLong * dataWidth >= SnapshotPipelineBits)
  }
  case class ResultPlan(registered: Boolean, instances: Int, dataWidth: Int) {
    val outputBits: Long = instances.toLong * dataWidth
    def latency: Int = if (registered) 1 else 0
    def boundaries: String = if (registered) "[\"requantize-output\"]" else "[]"
    def metadata: String =
      s"""{"data_width":$dataWidth,"estimated_output_bits":$outputBits,"boundaries":$boundaries,"additional_latency":$latency}"""
  }
  def resultPlan(enable: Boolean, instances: Int, dataWidth: Int): ResultPlan = {
    require(instances > 0 && dataWidth > 0)
    // A replicated narrow output still drives physically distributed addressed
    // queues. Above a 128-bit aggregate output budget, separate the measured
    // rounding/saturation -> queue destination path with a local elastic cut.
    // This is a structural placement heuristic, not a prediction of slack.
    ResultPlan(enable && instances > 1 && instances.toLong * dataWidth > 128L,
      instances, dataWidth)
  }
  case class StageResultPlan(stage: Int, instances: Int, nodes: Seq[(Int, ResultPlan)]) {
    def latency: Int = nodes.map(_._2.latency).sum
    def metadata: String = {
      val entries = nodes.map { case (node, plan) =>
        s"""{"node":$node,"pipeline":${plan.metadata}}"""
      }.mkString("[", ",", "]")
      s"""{"stage":$stage,"scalar_instances":$instances,"nodes":$entries,"additional_latency":$latency}"""
    }
  }
  case class StageControlPlan(registered: Boolean, instances: Seq[Int]) {
    def latency: Int = if (registered) 1 else 0
    def totalInstances: Long = instances.map(_.toLong).sum
    def metadata: String = {
      val boundaries = if (registered) "[\"stage-control\"]" else "[]"
      s"""{"scalar_instances":${instances.mkString("[", ",", "]")},"total_scalar_instances":$totalInstances,"boundaries":$boundaries,"additional_launch_latency":$latency,"registered_start":$registered}"""
    }
  }
  def stageControlPlan(enable: Boolean, instances: Seq[Int]): StageControlPlan = {
    require(instances.forall(_ > 0))
    // One root state decode reaches every replicated scalar chain's reset and
    // acceptance gates. Split that measured control path at larger aggregate
    // replication; the start pulse must advance with active/running controls.
    StageControlPlan(enable && instances.size > 1 && instances.map(_.toLong).sum > 128L, instances)
  }
  def enabled: Boolean = sys.props.getOrElse("nn2hl.pipelining", "0") match {
    case "0" => false
    case "1" => true
    case value => throw new IllegalArgumentException(s"nn2hl.pipelining must be 0 or 1: $value")
  }
  case class Plan(registerEligibility: Boolean, estimatedLevels: Int,
                  registerWriteCommand: Boolean = false, registerResponse: Boolean = false,
                  completionLevels: Int = 0, registerWriteEligibility: Boolean = false,
                  registerWriteCompletion: Boolean = false,
                  registerReadClassification: Boolean = false,
                  classificationTerms: Long = 0L, registerReadPortEligibility: Boolean = false,
                  responseConnections: Long = 0L, ramResponseGroups: Int = 0,
                  registerReadInitialization: Boolean = false, readInitializationTerms: Long = 0L) {
    def registerRamResponse: Boolean = ramResponseGroups > 0
    // Use existing occupancy for admission at the wide response boundary.
    // This removes response.ready -> response.fire -> read.ready lookahead;
    // full queues recover on the following clock, without new payload storage.
    def registerReadAdmission: Boolean = registerEligibility && registerResponse
    // Every registered candidate already has a port/slot-local valid bit. Use
    // that ownership for exclusion feedback instead of distributing slot-wide
    // prepared to every mask bit. Initial preparation and issue ordering retain
    // their existing registered barriers; no extra storage or latency is added.
    def localCandidateMaskOwnership: Boolean = registerEligibility
    def candidateMaskControlMetadata(lanes: Int, banks: Int, slots: Int): String = {
      val groups = if (localCandidateMaskOwnership) lanes.toLong * slots else 0L
      val exclusionLanes = if (localCandidateMaskOwnership) banks else 0
      val ownership = if (localCandidateMaskOwnership) "local-valid"
        else if (registerEligibility) "slot-prepared" else "none"
      s"""{"ownership":"$ownership","local_groups":$groups,"exclusion_lanes_per_group":$exclusionLanes,"reused_valid_bits":$groups,"additional_register_bits":0,"additional_latency":0}"""
    }
    def readClassificationFormat: String = if (!registerReadClassification) "none"
      else if (registerReadPortEligibility) "port-lanes" else "row-relations"
    def additionalReadLatency: Int = (if (registerReadInitialization) 1 else 0) +
      (if (registerReadClassification) 1 else 0) +
      (if (registerEligibility) 1 else 0) + (if (registerRamResponse) 1 else 0) +
      (if (registerResponse) 1 else 0)
    def additionalWriteLatency: Int = (if (registerWriteCommand) 1 else 0) + (if (registerWriteEligibility) 1 else 0)
    def depth: Int = additionalReadLatency max additionalWriteLatency
    def boundaries: Seq[String] = Seq(
      Option.when(registerReadInitialization)("read-initialization"),
      Option.when(registerReadClassification)("read-classification"),
      Option.when(registerEligibility)("bank-eligibility"),
      Option.when(registerWriteEligibility)("write-eligibility"),
      Option.when(registerWriteCommand)("write-command"),
      Option.when(registerRamResponse)("ram-response"),
      Option.when(registerResponse)("response-delivery")).flatten
    override def toString: String =
      s"automatic-memory-pipeline-v$version depth=$depth additional-read-latency=$additionalReadLatency additional-write-latency=$additionalWriteLatency boundaries=${boundaries.mkString(",")} registered-read-admission=$registerReadAdmission registered-write-completion=$registerWriteCompletion read-classification=$readClassificationFormat estimated-classification-terms=$classificationTerms estimated-selection-levels=$estimatedLevels estimated-completion-levels=$completionLevels ram-response-groups=$ramResponseGroups estimated-response-connections=$responseConnections estimated-read-initialization-terms=$readInitializationTerms local-candidate-mask-ownership=$localCandidateMaskOwnership"
  }
  private def bits(n: Int): Int = if (n <= 1) 0 else 32 - Integer.numberOfLeadingZeros(n - 1)
  def plan(enable: Boolean, lanes: Int, banks: Int, slots: Int, capacity: Int,
           dataWidth: Int = HardwareConfig.activationBitWidth): Plan = {
    require(dataWidth > 0)
    // Bank decode, lane priority/address mux, circular priority and slot mux.
    // A six-level budget motivates splitting two cascaded selection networks.
    // Dual-port lane halves are statically disjoint; each port sees B lanes.
    val laneLevels = bits(banks)
    val slotLevels = bits(slots)
    val decode = if (banks > 1 && capacity > 1) 1 else 0
    val levels = decode + 2 * laneLevels + 2 * slotLevels + (if (slots > 1) 1 else 0)
    val selection = enable && laneLevels > 0 && slots > 1 && levels > 6
    // Lane arrival reduction, FIFO-head mux and downstream acceptance. The
    // measured wide-fabric path continues into cache write enables. Separate
    // that consumer cone from completion once their binary depth exceeds six.
    val completion = bits(lanes) + slotLevels + 1
    // The routed command -> completion/head lookahead -> next-command path
    // needs a second write cut at larger selector depths. Preparing each slot's
    // port candidate first leaves only head selection in that feedback stage.
    // One-hot broadcast selection terms across slots and physical ports. This
    // is a wiring/selection footprint, not a prediction of routed LUTs/slack.
    // The registered row matrix at 32768 terms uses 93% of this target's LUTs
    // and congests routing; retain it only within the smaller validated budget.
    val classificationTerms = lanes.toLong * slots * banks * banks
    val classify = selection && levels > 12
    // Each physical return can feed B logical lanes in every reservation slot.
    // Split the measured BRAM -> buffer mux -> lane mux path once this global
    // bit-connection footprint exceeds the smaller validated fabric budget.
    // Slot-local DATA copies reduce return fanout; identity/masks remain shared
    // per port. These are wiring estimates, not predictions of routed timing.
    val responseConnections = lanes.toLong * banks * slots * dataWidth
    val captureReturn = selection && capacity > banks && responseConnections > 8192L
    // The measured traversal -> needed path combines address generation with
    // a non-power-of-two range check and distributed slot initialization.
    // Use the reserved request register as the cut at larger replicated range
    // decode footprints. This budget is structural, not a slack prediction.
    val readInitializationTerms = lanes.toLong * slots * bits(capacity)
    val initializeRead = selection && (capacity & (capacity - 1)) != 0 && readInitializationTerms >= ReadInitializationTermsBudget
    Plan(selection, levels, registerWriteCommand = selection,
      registerResponse = enable && slots > 1 && completion > 6,
      completionLevels = completion, registerWriteEligibility = selection && levels > 10,
      registerWriteCompletion = selection && levels > 10 && completion > 6,
      // The P32 routed candidate feedback crosses priority, address selection
      // and row comparison. Register immutable bank/broadcast classification
      // before that candidate stage at the larger structural selector depths.
      registerReadClassification = classify, classificationTerms = classificationTerms,
      registerReadPortEligibility = classify && classificationTerms > 16384L,
      responseConnections = responseConnections, ramResponseGroups = if (captureReturn) slots else 0,
      registerReadInitialization = initializeRead, readInitializationTerms = readInitializationTerms)
  }
  /** Board sidecar uses the same planner and execution geometry as the fabric. */
  def metadata(parallelism: Int, capacity: Int, dual: Boolean,
               dataWidth: Int = HardwareConfig.activationBitWidth,
               stageInstances: Seq[Int] = Seq.empty,
               resultStages: Seq[StageResultPlan] = Seq.empty,
               replayStages: Seq[(Int, ReplayPlan)] = Seq.empty,
               operandStages: Seq[(Int, AddOperandPlan)] = Seq.empty,
               sharedRequantizers: Int = 0): String = {
    val banks = if (dual) parallelism / 2 else parallelism
    val selected = if (parallelism == 1) Plan(false, 0) else plan(enabled, parallelism, banks, 4, capacity, dataWidth)
    val boundaries = selected.boundaries.map(b => s"\"$b\"").mkString("[", ",", "]")
    val control = stageControlPlan(enabled && parallelism > 1, stageInstances)
    val architecture = architecturalPlan(enabled, parallelism, stageInstances)
    val replay = replayStages.map { case (stage, plan) =>
      s"""{"stage":$stage,"pipeline":${plan.metadata}}"""
    }.mkString("[", ",", "]")
    val skidSlots = if (enabled && parallelism > 1) sharedRequantizers else 0
    val operands = operandStages.map { case (stage, plan) =>
      s"""{"stage":$stage,"pipeline":${plan.metadata}}"""
    }.mkString("[", ",", "]")
    s"""{"version":$version,"enabled":$enabled,"architecture":${architecture.metadata},"lanes":$parallelism,"banks":$banks,"slots":${if (parallelism == 1) 0 else 4},"capacity":$capacity,"data_width":$dataWidth,"depth":${selected.depth},"stage_count":${selected.boundaries.size},"additional_read_latency":${selected.additionalReadLatency},"additional_write_latency":${selected.additionalWriteLatency},"boundaries":$boundaries,"estimated_read_initialization_terms":${selected.readInitializationTerms},"registered_read_admission":${selected.registerReadAdmission},"registered_write_completion":${selected.registerWriteCompletion},"write_candidate_refill_interval":${if (selected.registerWriteEligibility) 2 else 1},"read_classification_format":"${selected.readClassificationFormat}","candidate_mask_control":${selected.candidateMaskControlMetadata(parallelism, banks, 4)},"estimated_classification_terms":${selected.classificationTerms},"estimated_levels":${selected.estimatedLevels},"estimated_completion_levels":${selected.completionLevels},"ram_response_data_groups":${selected.ramResponseGroups},"estimated_response_connections":${selected.responseConnections},"stage_control":${control.metadata},"shared_requantize_skid_slots":$skidSlots,"result_delivery":${resultStages.map(_.metadata).mkString("[", ",", "]")},"replay_delivery":$replay,"operand_delivery":$operands,"conv_result_addresses_in_logic":${enabled && parallelism > 1 && LogicConvResultAddresses}}"""
  }

}
