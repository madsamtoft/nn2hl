package config

/** Structural estimates, not predictions of physical slack. Version whenever
  * selection rules or transaction boundaries change. Each supported boundary
  * has an explicit reservation/commit protocol; this is not arbitrary retiming.
  */
object MemoryPipelining {
  val version = 32

  // Each entry counts simultaneous outputs of one registered level.
  // Trees shrink toward a winner, distributions grow toward local copies,
  // and parallel groups never add serial latency for independent work.
  case class Network(kind: String, inputs: Int, radix: Int, levels: Vector[Int]) {
    def depth: Int = levels.size
    def active: Boolean = levels.nonEmpty
    def metadata: String =
      s"""{"kind":"$kind","inputs":$inputs,"radix":$radix,"levels":${levels.mkString("[", ",", "]")},"depth":$depth}"""
  }
  val bypass = Network("bypass", 0, 0, Vector.empty)
  private def ceil(n: Int, group: Int): Int = 1 + (n - 1) / group
  private def layers(n: Int, radix: Int): Vector[Int] = {
    require(n > 0 && radix >= 2)
    val groups = ceil(n, radix)
    if (groups == 1) Vector(1) else groups +: layers(groups, radix)
  }
  private def tree(enable: Boolean, n: Int, radix: Int): Network =
    if (!enable) bypass else Network("selection", n, radix, layers(n, radix))
  private def parallel(enable: Boolean, n: Int, group: Int): Network =
    if (!enable) bypass else Network("parallel", n, group, Vector(ceil(n, group)))
  def distribution(enable: Boolean, copies: Int, radix: Int): Network =
    if (!enable) bypass else Network("distribution", copies, radix,
      layers(copies, radix).dropRight(1).reverse :+ copies)

  val LogicLevels = 6
  // Priority and payload each spend one binary level per doubling.
  val PriorityRadix = 1 << (LogicLevels / 2)
  val ControlFanout = 8
  val ResponseBudget = 8192L
  val ClassificationBudget = 16384L
  case class ArchitecturalPlan(write: Network, control: Network) {
    def fabricWriteDepth: Int = write.depth
    def controlGroupSize: Int = if (control.active) ControlFanout else 0
    def writeCapacity: Int = 2 * write.depth
    def controlLatency: Int = control.depth
    def metadata: String =
      s"""{"write":${write.metadata},"control":${control.metadata},"fabric_write_latency":$fabricWriteDepth,"fabric_write_capacity":$writeCapacity,"registered_write_admission":${writeCapacity > 0},"control_group_size":$controlGroupSize,"local_control_latency":$controlLatency}"""
  }
  def architecturalPlan(enable: Boolean, lanes: Int, instances: Seq[Int]): ArchitecturalPlan = {
    require(lanes > 0 && instances.forall(_ > 0))
    val selected = enable && lanes >= 16 && instances.nonEmpty
    val largest = instances.maxOption.getOrElse(1)
    ArchitecturalPlan(parallel(selected, lanes, 16),
      distribution(selected && largest > ControlFanout, ceil(largest, ControlFanout), ControlFanout))
  }
  // Split the measured operand-FIFO read -> Add arithmetic path when the
  // aggregate paired-input width reaches the replicated INT8 P16 footprint.
  val AddOperandBitsBudget = 256L
  case class AddOperandPlan(groups: Network, instances: Int, primaryWidth: Int, skipWidth: Int) {
    def registered: Boolean = groups.active
    def latency: Int = groups.depth
    def metadata: String = {
      val boundaries = if (registered) "[\"paired-add-operands\"]" else "[]"
      s"""{"groups":${groups.metadata},"scalar_instances":$instances,"primary_width":$primaryWidth,"skip_width":$skipWidth,"aggregate_input_bits":${instances.toLong * (primaryWidth.toLong + skipWidth)},"boundaries":$boundaries,"additional_latency":$latency}"""
    }
  }
  def addOperandPlan(enable: Boolean, instances: Int, primaryWidth: Int, skipWidth: Int): AddOperandPlan = {
    require(instances > 0 && primaryWidth > 0 && skipWidth > 0)
    val pair = primaryWidth.toLong + skipWidth
    AddOperandPlan(parallel(enable && instances > 1 && instances * pair >= AddOperandBitsBudget,
      instances, (AddOperandBitsBudget / pair).toInt max 1),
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
  val ReadInitializationTermsBudget = 480L
  def snapshotPlan(enable: Boolean, taps: Int): Network =
    distribution(enable, ceil(taps, SnapshotCommandTaps), SnapshotCommandTaps)

  case class ReplayPlan(selection: Network, broadcast: Network, snapshot: Network,
                        instances: Int, taps: Int, dataWidth: Int, parameters: Network) {
    def registered: Boolean = selection.active
    def registerSnapshot: Boolean = snapshot.active
    def registerParameters: Boolean = parameters.active
    // Final selection and the first broadcast roots share the elastic cut.
    def latency: Int = if (registered) selection.depth + broadcast.depth - 1 else 0
    def metadata: String = {
      val boundaries = if (registered) "[\"conv-replay\"]" else "[]"
      s"""{"selection":${selection.metadata},"broadcast":${broadcast.metadata},"snapshot":${snapshot.metadata},"parameters":${parameters.metadata},"scalar_instances":$instances,"taps":$taps,"data_width":$dataWidth,"snapshot_bits":${taps.toLong * dataWidth},"broadcast_bits":${instances.toLong * dataWidth},"boundaries":$boundaries,"additional_latency":$latency,"capacity":${if (registered) latency + 1 else 0},"registered_ready":$registered,"parameter_response_latency":${parameters.depth},"snapshot_commit_latency":${snapshot.depth}}"""
    }
  }
  def replayPlan(enable: Boolean, instances: Int, taps: Int, dataWidth: Int): ReplayPlan = {
    require(instances > 0 && taps > 0 && dataWidth > 0)
    val cut = enable && instances > 1 && instances.toLong * dataWidth >= ReplayBroadcastBits &&
      taps.toLong * dataWidth >= ReplaySelectionBits
    val group = (ReplayBroadcastBits / dataWidth).toInt max 1
    ReplayPlan(tree(cut, taps, (ReplaySelectionBits / dataWidth).toInt max 2),
      distribution(cut, ceil(instances, group), group max 2),
      snapshotPlan(enable && taps.toLong * dataWidth >= SnapshotPipelineBits, taps),
      instances, taps, dataWidth, parallel(enable, instances, 1))
  }
  case class ResultPlan(groups: Network, instances: Int, dataWidth: Int) {
    val outputBits: Long = instances.toLong * dataWidth
    def registered: Boolean = groups.active
    def latency: Int = groups.depth
    def boundaries: String = if (registered) "[\"requantize-output\"]" else "[]"
    def metadata: String =
      s"""{"groups":${groups.metadata},"data_width":$dataWidth,"estimated_output_bits":$outputBits,"boundaries":$boundaries,"additional_latency":$latency}"""
  }
  def resultPlan(enable: Boolean, instances: Int, dataWidth: Int): ResultPlan = {
    require(instances > 0 && dataWidth > 0)
    // A replicated narrow output still drives physically distributed addressed
    // queues. Above a 128-bit aggregate output budget, separate the measured
    // rounding/saturation -> queue destination path with a local elastic cut.
    // This is a structural placement heuristic, not a prediction of slack.
    ResultPlan(parallel(enable && instances > 1 && instances.toLong * dataWidth > 128L,
      instances, (128 / dataWidth) max 1),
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
  case class StageControlPlan(groups: Network, instances: Seq[Int]) {
    def registered: Boolean = groups.active
    def latency: Int = groups.depth
    def totalInstances: Long = instances.map(_.toLong).sum
    def metadata: String = {
      val boundaries = if (registered) "[\"stage-control\"]" else "[]"
      s"""{"groups":${groups.metadata},"scalar_instances":${instances.mkString("[", ",", "]")},"total_scalar_instances":$totalInstances,"boundaries":$boundaries,"additional_launch_latency":$latency,"registered_start":$registered}"""
    }
  }
  def stageControlPlan(enable: Boolean, instances: Seq[Int]): StageControlPlan = {
    require(instances.forall(_ > 0))
    // One root state decode reaches every replicated scalar chain's reset and
    // acceptance gates. Split that measured control path at larger aggregate
    // replication; the start pulse must advance with active/running controls.
    StageControlPlan(distribution(enable && instances.size > 1 && instances.map(_.toLong).sum > 128L,
      instances.size, 128), instances)
  }
  def enabled: Boolean = HardwareConfig.binaryProperty("nn2hl.pipelining")
  case class Plan(initialization: Network = bypass, classification: Network = bypass,
                  eligibility: Network = bypass, writeEligibility: Network = bypass,
                  writeCommand: Network = bypass, ramResponse: Network = bypass,
                  response: Network = bypass, estimatedLevels: Int = 0, completionLevels: Int = 0,
                  classificationTerms: Long = 0L, responseConnections: Long = 0L,
                  readInitializationTerms: Long = 0L, readClassificationFormat: String = "none") {
    def registerReadInitialization: Boolean = initialization.active
    def registerReadClassification: Boolean = classification.active
    def registerReadPortEligibility: Boolean = readClassificationFormat == "port-lanes"
    def registerEligibility: Boolean = eligibility.active
    def registerWriteEligibility: Boolean = writeEligibility.active
    def registerWriteCommand: Boolean = writeCommand.active
    def registerWriteCompletion: Boolean = writeCommand.kind == "reduction"
    def registerRamResponse: Boolean = ramResponse.active
    def ramResponseGroups: Int = ramResponse.levels.lastOption.getOrElse(0)
    def registerResponse: Boolean = response.active
    def writeRefillInterval: Int = 1 + writeEligibility.depth + (writeCommand.depth - 1 max 0)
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
    val networks = Seq("read-initialization" -> initialization, "read-classification" -> classification,
      "bank-eligibility" -> eligibility, "write-eligibility" -> writeEligibility,
      "write-command" -> writeCommand, "ram-response" -> ramResponse, "response-delivery" -> response)
      .filter(_._2.active)
    // One leader per unique enabled address, shared by a bounded port group.
    // The classification and initialization branches read the same reservation.
    val representativeDistribution: Network = distribution(
      classification.active && eligibility.depth > 1, ceil(eligibility.inputs max 1, ControlFanout), ControlFanout)
    // The priority tree carries the leader's own lane number. Only its final
    // broadcast mask needs the matching tags of the other lanes.
    def tagOverlap: Int = if (classification.kind == "selection")
      (classification.depth - 1) min (eligibility.depth - 1) else 0
    def classificationDepth: Int = (classification.depth - tagOverlap) max representativeDistribution.depth
    def preparationDepth: Int = initialization.depth max classificationDepth
    // Reduce the issue mask while the synchronous data travels to assembly.
    // Only the completion bit needs aligning when the RAM branch is longer.
    def returnLatency: Int = 1 + ramResponse.depth
    def completionFromIssue: Boolean = response.depth > 1
    def completionAlignment: Int =
      if (completionFromIssue) (returnLatency - (response.depth - 1)) max 0 else 0
    def additionalReadLatency: Int = preparationDepth + eligibility.depth + ramResponse.depth +
      response.depth + completionAlignment - (if (completionFromIssue) returnLatency else 0)
    def readSchedule: String =
      s"""{"representative_distribution":${representativeDistribution.metadata},"preparation_depth":$preparationDepth,"tag_overlap":$tagOverlap,"completion_from_issue":$completionFromIssue,"completion_alignment":$completionAlignment}"""
    def additionalWriteLatency: Int = writeEligibility.depth + writeCommand.depth
    def depth: Int = additionalReadLatency max additionalWriteLatency
    def boundaries: Seq[String] = networks.map(_._1)
    def structures: String = networks.map { case (name, network) =>
      s""""$name":${network.metadata}"""
    }.mkString("{", ",", "}")
    override def toString: String =
      s"automatic-memory-pipeline-v$version depth=$depth additional-read-latency=$additionalReadLatency additional-write-latency=$additionalWriteLatency structures=$structures schedule=$readSchedule registered-read-admission=$registerReadAdmission registered-write-completion=$registerWriteCompletion read-classification=$readClassificationFormat estimated-classification-terms=$classificationTerms estimated-selection-levels=$estimatedLevels estimated-completion-levels=$completionLevels ram-response-groups=$ramResponseGroups estimated-response-connections=$responseConnections estimated-read-initialization-terms=$readInitializationTerms local-candidate-mask-ownership=$localCandidateMaskOwnership"
  }
  private def bits(n: Int): Int = if (n <= 1) 0 else 32 - Integer.numberOfLeadingZeros(n - 1)
  def plan(enable: Boolean, lanes: Int, banks: Int, slots: Int, capacity: Int,
           dataWidth: Int = HardwareConfig.activationBitWidth): Plan = {
    require(dataWidth > 0 && slots > 0 && lanes > 0 && banks > 0 && capacity > 0)
    // Bank decode, lane priority/address mux, circular priority and slot mux.
    // A six-level budget motivates splitting two cascaded selection networks.
    // Dual-port lane halves are statically disjoint; each port sees B lanes.
    val laneLevels = bits(banks)
    val slotLevels = bits(slots)
    val decode = if (banks > 1 && capacity > 1) 1 else 0
    val levels = decode + 2 * laneLevels + 2 * slotLevels + (if (slots > 1) 1 else 0)
    val selection = enable && laneLevels > 0 && slots > 1 && levels > LogicLevels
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
    // Slot and lane-range copies reduce fanout of data and masks. These are wiring estimates, not predictions of routed timing.
    val responseConnections = lanes.toLong * banks * slots * dataWidth
    val captureReturn = selection && capacity > banks && responseConnections > ResponseBudget
    // The measured traversal -> needed path combines address generation with
    // a non-power-of-two range check and distributed slot initialization.
    // Use the reserved request register as the cut at larger replicated range
    // decode footprints. This budget is structural, not a slack prediction.
    val readInitializationTerms = lanes.toLong * slots * bits(capacity)
    val initializeRead = selection && (capacity & (capacity - 1)) != 0 && readInitializationTerms >= ReadInitializationTermsBudget
    val wideWrite = selection && levels > 10
    val portLanes = classify && classificationTerms > ClassificationBudget
    val tagTree = portLanes && bits(capacity) - laneLevels > laneLevels
    val returnLanes = (ResponseBudget / lanes / dataWidth).toInt max 1
    val returnGroups = slots * ceil(banks, returnLanes)
    val delivery = enable && slots > 1 && completion > LogicLevels
    Plan(
      initialization = parallel(initializeRead, lanes, (ReadInitializationTermsBudget / slots / (bits(capacity) max 1)).toInt max 1),
      classification = if (tagTree) tree(true, banks, PriorityRadix)
        else parallel(classify, lanes, (ClassificationBudget / slots / banks / banks).toInt max 1),
      eligibility = tree(selection, banks, PriorityRadix),
      writeEligibility = tree(wideWrite, banks, PriorityRadix),
      writeCommand = if (wideWrite && completion > LogicLevels)
        tree(true, lanes, 1 << LogicLevels).copy(kind = "reduction") else parallel(selection, lanes, lanes),
      ramResponse = distribution(captureReturn, returnGroups, ControlFanout),
      response = if (delivery) tree(true, lanes, 1 << ((LogicLevels - slotLevels - 1) max 1)).copy(kind = "reduction") else bypass,
      estimatedLevels = levels, completionLevels = completion, classificationTerms = classificationTerms,
      responseConnections = responseConnections, readInitializationTerms = readInitializationTerms,
      readClassificationFormat = if (portLanes) "port-lanes" else if (classify) "row-relations" else "none")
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
    val selected = if (parallelism == 1) Plan() else plan(enabled, parallelism, banks, 4, capacity, dataWidth)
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
    s"""{"version":$version,"enabled":$enabled,"architecture":${architecture.metadata},"lanes":$parallelism,"banks":$banks,"slots":${if (parallelism == 1) 0 else 4},"capacity":$capacity,"data_width":$dataWidth,"depth":${selected.depth},"structures":${selected.structures},"read_schedule":${selected.readSchedule},"stage_count":${selected.networks.map(_._2.depth).sum},"additional_read_latency":${selected.additionalReadLatency},"additional_write_latency":${selected.additionalWriteLatency},"boundaries":$boundaries,"estimated_read_initialization_terms":${selected.readInitializationTerms},"registered_read_admission":${selected.registerReadAdmission},"registered_write_completion":${selected.registerWriteCompletion},"write_candidate_refill_interval":${selected.writeRefillInterval},"read_classification_format":"${selected.readClassificationFormat}","candidate_mask_control":${selected.candidateMaskControlMetadata(parallelism, banks, 4)},"estimated_classification_terms":${selected.classificationTerms},"estimated_levels":${selected.estimatedLevels},"estimated_completion_levels":${selected.completionLevels},"ram_response_data_groups":${selected.ramResponseGroups},"estimated_response_connections":${selected.responseConnections},"stage_control":${control.metadata},"shared_requantize_skid_slots":$skidSlots,"result_delivery":${resultStages.map(_.metadata).mkString("[", ",", "]")},"replay_delivery":$replay,"operand_delivery":$operands,"conv_result_addresses_in_logic":${enabled && parallelism > 1 && LogicConvResultAddresses}}"""
  }

}
