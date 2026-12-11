package memory

import chisel3._
import chisel3.util.log2Ceil
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import java.nio.file.{Files, Path}
import org.scalatest.flatspec.AnyFlatSpec
import scala.jdk.CollectionConverters._

private class ParameterMemoryHarness(bits: Int, depth: Int, file: String) extends Module {
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val address = Input(UInt(math.max(1, log2Ceil(depth)).W))
    val data = Output(UInt(bits.W))
  })
  val memory = Module(new ParameterMemory(bits, depth, file))
  memory.io.clock := clock
  memory.io.enable := io.enable
  memory.io.address := io.address
  io.data := memory.io.data
}

private class DualReadParameterMemoryHarness(bits: Int, depth: Int, file: String) extends Module {
  val io = IO(new Bundle {
    val enable = Input(Vec(2, Bool()))
    val address = Input(Vec(2, UInt(math.max(1, log2Ceil(depth)).W)))
    val data = Output(Vec(2, UInt(bits.W)))
  })
  val memory = Module(new DualReadParameterMemory(bits, depth, file))
  memory.io.clock := clock
  memory.io.enable := io.enable
  memory.io.address := io.address
  io.data := memory.io.data
}

class ParameterMemorySpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "enabled synchronous parameter ROM"

  // Include high address bits so aliasing a bank onto a lower bank changes data.
  private def value(address: Int, bits: Int): BigInt = {
    val offset = address & 4095
    // An odd increment gives each tested bank a distinct byte at the same
    // offset, so losing any high bank-address bit cannot alias the oracle.
    val mixed = ((offset.toLong * 73) ^ (offset >>> 6) ^ 0xa55a39c7L) +
      (address >>> 12).toLong * 91
    BigInt(mixed) & ((BigInt(1) << bits) - 1)
  }

  it should "read two addresses in one edge and hold each disabled port independently" in {
    val bits = 8
    val depth = 4097
    val directory = Path.of("build", "test-memory")
    Files.createDirectories(directory)
    val file = Files.createTempFile(directory, "dual-read-parameter-rom-", ".hex")
    try {
      Files.write(file, (0 until depth).map(a => f"${value(a, bits).toInt}%02x").asJava)
      test(new DualReadParameterMemoryHarness(bits, depth, file.toString))
        .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
          val held = Array.fill[Option[BigInt]](2)(None)
          val reads = Seq(
            (Some(2), Some(7)),
            (Some(4096), Some(0)),
            (None, Some(4096)),
            (Some(63), None),
            (Some(4096), Some(4096)),
            (Some(1), Some(4095)),
            (None, None)
          )
          for ((a, b) <- reads) {
            val addresses = Seq(a, b)
            for ((address, port) <- addresses.zipWithIndex) {
              dut.io.enable(port).poke(address.nonEmpty.B)
              dut.io.address(port).poke(address.getOrElse(8191).U)
              held(port).foreach(expected => dut.io.data(port).expect(expected.U))
            }
            dut.clock.step()
            for ((address, port) <- addresses.zipWithIndex) {
              address.foreach(row => held(port) = Some(value(row, bits)))
              held(port).foreach(expected => dut.io.data(port).expect(expected.U))
            }
          }
        }
    } finally Files.deleteIfExists(file)
  }

  for ((bits, depth) <- Seq((8, 1), (32, 912), (8, 4097), (8, 65537),
                            (8, 466944), (8, 715008))) {
    it should s"retain one-cycle reads and disabled output at $depth x $bits across depth boundaries" in {
      val directory = Path.of("build", "test-memory")
      Files.createDirectories(directory)
      val file = Files.createTempFile(directory, "parameter-rom-", ".hex")
      val writer = Files.newBufferedWriter(file)
      try {
        val digits = (bits + 3) / 4
        for (address <- 0 until depth) {
          val hex = value(address, bits).toString(16)
          writer.write("0" * (digits - hex.length) + hex)
          writer.newLine()
        }
      } finally writer.close()
      try {
        val banks = ParameterMemory.banks(depth, file.toString)
        assert(banks.map(_._1).sum == depth)
        assert(banks.forall { case (size, _) => size > 0 && size <= 4096 })
        val reconstructed = banks.flatMap { case (_, path) => Files.readAllLines(Path.of(path)).asScala }
        assert(reconstructed == Files.readAllLines(file).asScala.toVector,
          "ROM partitions must retain every original word in address order")
        test(new ParameterMemoryHarness(bits, depth, file.toString))
          .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
            dut.clock.setTimeout(0)
            dut.io.enable.poke(true.B)
            dut.io.address.poke(0.U)
            dut.clock.step()
            var held = value(0, bits)
            dut.io.data.expect(held.U)
            def cycle(address: Int, enable: Boolean): Unit = {
              dut.io.enable.poke(enable.B)
              dut.io.address.poke(address.U)
              dut.io.data.expect(held.U) // no combinational read or address leak
              dut.clock.step()
              if (enable) held = value(address, bits)
              dut.io.data.expect(held.U) // exactly one edge, with enable hold
            }
            // Exercise both sides of every 4K boundary, including the 32K/64K
            // hard-cascade boundaries and the partial final bank. Reverse order
            // and consecutive enabled reads expose a delayed bank selector.
            val boundaries = (0 to depth by 4096).flatMap(a => Seq(a - 1, a, a + 1))
            val addresses = (boundaries ++ Seq(depth - 1, depth / 2)).filter(a => a >= 0 && a < depth).distinct
            for (address <- addresses ++ addresses.reverse) cycle(address, enable = true)
            val invalidAddress = (BigInt(1) << math.max(1, log2Ceil(depth))) - 1
            for (address <- addresses.take(20)) {
              cycle(address, enable = true)
              cycle(invalidAddress.toInt, enable = false)
              cycle(0, enable = false)
              cycle(depth - 1, enable = false)
              cycle(depth - 1 - address, enable = true)
            }
          }
      } finally Files.deleteIfExists(file)
    }
  }
}
