package fpga

import chisel3._
import interfaces.StreamPort
import org.json4s._
import org.json4s.native.JsonMethods._
import scala.sys.process._

/** Elaboration-time input configuration. Python owns preprocessing and ONNX rounding. */
object InputConfiguration {
  def generate(model: String, mode: String, contract: Option[String]): String = {
    val python = sys.env.getOrElse("PYTHON", "python3")
    val command = Seq(python, "-B", "-m", "scripts.input_quantization", "--model", model, "--mode", mode) ++
      contract.toSeq.flatMap(c => Seq("--contract", c))
    command.!!
  }

  def table(json: String): Option[Seq[Int]] = {
    implicit val formats: Formats = DefaultFormats
    val configuration = parse(json)
    (configuration \ "mode").extract[String] match {
      case "quantized" => None
      case "raw-uint8" => Some((configuration \ "lut").extract[Seq[Int]])
      case mode => throw new IllegalArgumentException(s"Unsupported input mode: $mode")
    }
  }
}

/** One shared combinational ROM before lane packing. No state, latency or BRAM.
  * Bit-plane truth tables lower to balanced constant selection logic rather than
  * a priority comparator chain. Output retains two's-complement byte encoding;
  * BytesToTensor casts it to SInt(8.W). Physical LUT mapping is a synthesis decision.
  */
class InputQuantizer(table: Seq[Int]) extends Module {
  require(table.length == 256 && table.forall(x => x >= 0 && x <= 255), "Expected 256 INT8 bytes")
  val io = IO(new Bundle {
    val in = Flipped(new StreamPort(UInt(8.W)))
    val out = new StreamPort(UInt(8.W))
  })
  private val bits = Wire(Vec(8, Bool()))
  for (bit <- 0 until 8) {
    val truth = table.zipWithIndex.foldLeft(BigInt(0)) { case (value, (entry, index)) =>
      if ((entry & (1 << bit)) != 0) value.setBit(index) else value
    }
    bits(bit) := truth.U(256.W)(io.in.bits)
  }
  io.out.bits := bits.asUInt
  io.out.valid := io.in.valid
  io.in.ready := io.out.ready
}
