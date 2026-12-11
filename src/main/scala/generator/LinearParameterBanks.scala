package generator

import chisel3._
import config.HardwareConfig._
import interfaces.TraversalOperatorIO
import memory.ParameterMemory
import operators.Linear
import stream.TensorStream.counterWidth
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths, Path}
import java.security.MessageDigest

case class LinearLane(lane: Int, parallelism: Int) {
  require(parallelism > 0 && (parallelism & (parallelism - 1)) == 0)
  require(lane >= 0 && lane < parallelism)
}

/** Compile-time neuron partitioning. Bank b, row r*features+k contains original
  * neuron b+r*P, feature k. No logical padding or full-ROM copies are generated.
  */
object LinearParameterBanks {
  val directory = Paths.get("generated/parameters/linear")

  def partition(values: Vector[BigInt], outputs: Int, features: Int, p: Int): Vector[Vector[BigInt]] = {
    require(outputs > 0 && features > 0 && p > 0 && (p & (p - 1)) == 0)
    require(BigInt(outputs) * features == values.size)
    Vector.tabulate(p)(b => (b until outputs by p).flatMap(o =>
      values.slice(o * features, (o + 1) * features)).toVector)
  }

  /** Content-addressed, portable paths: simulator and Vivado consume identical
    * two's-complement rows. Existing model artifacts are never rewritten.
    */
  def file(values: Vector[BigInt], bits: Int, root: Path = directory): String = {
    require(values.nonEmpty && bits > 0)
    val mask = (BigInt(1) << bits) - 1
    val digits = (bits + 3) / 4
    val contents = values.map { v =>
      require(v >= -(BigInt(1) << (bits - 1)) && v < (BigInt(1) << (bits - 1)))
      val hex = (v & mask).toString(16)
      "0" * (digits - hex.length) + hex
    }.mkString("", "\n", "\n")
    val digest = MessageDigest.getInstance("SHA-256").digest(contents.getBytes(UTF_8))
      .map(b => f"${b & 0xff}%02x").mkString
    Files.createDirectories(root)
    val path = root.resolve(s"int${bits}_$digest.hex")
    if (!Files.exists(path) || new String(Files.readAllBytes(path), UTF_8) != contents)
      Files.write(path, contents.getBytes(UTF_8))
    path.toString
  }
}

/** One external parameter feeder and one unchanged scalar core. Every lane is
  * wired exclusively to its neuron bank, so simultaneous requests never contend.
  * ROMs issue on scalar acceptance, AFTER variable-latency activation delivery;
  * their enabled responses reach accumulate exactly one clock later. No queue
  * or shared ready path is needed on this conflict-free parameter boundary.
  */
class LaneLinear(inFeatures: Int, weights: Vector[BigInt], biases: Vector[BigInt], sharedMac: Boolean = false) extends Module {
  require(inFeatures > 0 && weights.size == biases.size * inFeatures)
  val io = IO(new TraversalOperatorIO(1, activationBitWidth, accumulatorBitWidth))
  val shared = if (sharedMac) Some(IO(new interfaces.SharedMacPort)) else None
  val core = Module(new Linear(inFeatures, sharedMac))
  shared.foreach(_ <> core.shared.get)
  core.io <> io
  if (biases.nonEmpty) {
    val weightMem = Module(new ParameterMemory(weightBitWidth, weights.size,
      LinearParameterBanks.file(weights, weightBitWidth)))
    val biasMem = Module(new ParameterMemory(biasBitWidth, biases.size,
      LinearParameterBanks.file(biases, biasBitWidth)))
    val address = RegInit(0.U(counterWidth(weights.size).W))
    val neuron = RegInit(0.U(counterWidth(biases.size).W))
    weightMem.io.clock := clock
    biasMem.io.clock := clock
    weightMem.io.enable := io.in.fire && io.in.bits.laneValid(0)
    weightMem.io.address := address
    biasMem.io.enable := io.in.fire && io.in.bits.laneValid(0) && io.in.bits.first
    biasMem.io.address := neuron
    core.parameters.weight := weightMem.io.data.asSInt
    core.parameters.bias := biasMem.io.data.asSInt
    // Advance on the original consume clock, keeping carry off the ROM-enable
    // acceptance cone even for non-power-of-two feature counts.
    when(core.parameterProgress.valid) {
      address := Mux(core.parameterProgress.last, 0.U, address + 1.U)
    }
    when(io.out.fire) { neuron := Mux(io.out.bits.last, 0.U, neuron + 1.U) }
    when(weightMem.io.enable) { assert(address < weights.size.U) }
    when(biasMem.io.enable) { assert(neuron < biases.size.U) }
  } else {
    // Empty assignments retain a scalar instance but allocate no parameter RAM.
    core.parameters := 0.U.asTypeOf(core.parameters)
    assert(!io.in.valid, "Empty Linear lane received work")
  }
}
