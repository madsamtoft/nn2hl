package memory

import chisel3._
import chisel3.util.{HasBlackBoxResource, log2Ceil, RegEnable}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import java.security.MessageDigest
import scala.jdk.CollectionConverters._

private class ParameterMemoryBank(dataWidth: Int, depth: Int, initFile: String)
  extends BlackBox(Map(
    "DATA_WIDTH" -> dataWidth,
    "DEPTH" -> depth,
    "ADDR_WIDTH" -> math.max(1, log2Ceil(depth)),
    "INIT_FILE" -> initFile
  )) with HasBlackBoxResource {

  override def desiredName: String = "ParameterMemoryBank"

  private val addressWidth = math.max(1, log2Ceil(depth))

  val io = IO(new Bundle {
    val clock = Input(Clock())
    val enable = Input(Bool())
    val address = Input(UInt(addressWidth.W))
    val data = Output(UInt(dataWidth.W))
  })

  addResource("/ParameterMemory.v")
}

object ParameterMemory {
  // Twelve address bits stay below the 7-series 64K x 1 hard-cascade case,
  // even when synthesis chooses a narrow aspect ratio. Applies to every model.
  private[memory] val bankAddressBits = 12
  private[memory] val bankDepth = 1 << bankAddressBits

  private[memory] def banks(depth: Int, initFile: String): Vector[(Int, String)] = {
    if (depth <= bankDepth) Vector(depth -> initFile)
    else {
      // Project parameter HEX is one word per line. Publish only slices of the
      // original data, with an exact (unpadded) final bank and content identities.
      val words = Files.readAllLines(Paths.get(initFile), UTF_8).asScala
        .map(_.trim).filter(_.nonEmpty).toVector
      require(words.size == depth, s"$initFile: expected $depth ROM words, found ${words.size}")
      val directory = Paths.get("generated/parameters/rom")
      Files.createDirectories(directory)
      words.grouped(bankDepth).map { bank =>
        val contents = bank.mkString("", "\n", "\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(contents.getBytes(UTF_8))
          .map(b => f"${b & 0xff}%02x").mkString
        val path = directory.resolve(s"$digest.hex")
        if (!Files.exists(path) || new String(Files.readAllBytes(path), UTF_8) != contents)
          Files.write(path, contents.getBytes(UTF_8))
        bank.size -> path.toString
      }.toVector
    }
  }
}

/** Enabled, one-edge ROM response with stable output while disabled. Banking
  * changes physical inference only; it neither pads nor rewrites model data.
  */
class ParameterMemory(dataWidth: Int, depth: Int, initFile: String) extends RawModule {
  require(dataWidth > 0 && depth > 0)
  private val addressWidth = math.max(1, log2Ceil(depth))
  val io = IO(new Bundle {
    val clock = Input(Clock())
    val enable = Input(Bool())
    val address = Input(UInt(addressWidth.W))
    val data = Output(UInt(dataWidth.W))
  })
  private val initializations = ParameterMemory.banks(depth, initFile)
  private val selection = if (initializations.size > 1)
    io.address(addressWidth - 1, ParameterMemory.bankAddressBits) else 0.U
  private val memories = initializations.zipWithIndex.map { case ((size, file), index) =>
    val bank = Module(new ParameterMemoryBank(dataWidth, size, file))
    bank.io.clock := io.clock
    bank.io.enable := io.enable && selection === index.U
    bank.io.address := io.address(math.min(addressWidth, ParameterMemory.bankAddressBits) - 1, 0)
    bank
  }
  if (memories.size == 1) io.data := memories.head.io.data
  else {
    // Capture the tag in parallel with the BRAM read, not after its response.
    // Both the selected bank's output and the tag hold when enable is low.
    val selected = withClock(io.clock) { RegEnable(selection, io.enable) }
    io.data := VecInit(memories.map(_.io.data))(selected)
  }
}
