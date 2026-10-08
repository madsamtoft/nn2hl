package controller

import chisel3._
import chisel3.util.RegEnable
import chiseltest._
import control.{Window, WindowLimits, WindowConfig, WindowControl, TraversalRequest}
import generator.MemoryHandler
import testutil.HandlerHarness
import interfaces.TensorStreamPort
import operators.Conv
import org.scalatest.flatspec.AnyFlatSpec
import java.nio.file.{Files, Path}

/** One input channel, two output channels, K=2, H=W=4, stride=1, padding=0.
  * Each output channel has nine values. This explicit writer reserves sixteen
  * addresses per channel: channel 0 uses 0..8, channel 1 uses 16..24.
  * WindowControl supplies the physical write address; the harness has no output
  * channel or position counter. ModelExecutor uses the same controller output.
  */
class ConvChannelAddressHarness(weightFile: String, biasFile: String) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(new TensorStreamPort(1, 8))
    val acceptOutput = Input(Bool())
    val tapFire = Output(Bool())
    val inputAddress = Output(UInt(4.W))
    val tapData = Output(SInt(8.W))
    val first = Output(Bool())
    val endGroup = Output(Bool())
    val lastTap = Output(Bool())
    val outputValid = Output(Bool())
    val writeEnable = Output(Bool())
    val outputChannel = Output(UInt(1.W))
    val writeAddress = Output(UInt(5.W))
    val writeData = Output(SInt(32.W))
    val done = Output(Bool())
    val inspectAddress = Input(UInt(5.W))
    val inspectData = Output(SInt(32.W))
  })

  val handler = Module(new MemoryHandler(32, 32, 16))
  HandlerHarness.defaults(handler)
  val loading = RegInit(true.B)
  handler.io.load.active := loading
  handler.io.load.stream <> io.in
  val start = RegNext(handler.io.load.stream.fire && handler.io.load.stream.bits.last, false.B)
  when(handler.io.load.stream.fire && handler.io.load.stream.bits.last) { loading := false.B }
  handler.io.writeConfig.start := start
  handler.io.read.start := start
  handler.io.writeConfig.length := 18.U
  handler.io.writeConfig.addressed := true.B

  val pattern = Window(1, 2, 4, 4, 2, 1, 0)
  val window = Module(new WindowControl(WindowLimits(Seq(pattern)), 32, physicalLayout = true))
  WindowConfig.assign(window.io.config, pattern)
  window.io.inputLayout.get := 0.U.asTypeOf(window.io.inputLayout.get)
  window.io.start := start

  val descriptor = Wire(new TraversalRequest(1, 32, 32))
  descriptor := 0.U.asTypeOf(descriptor)
  descriptor.address(0) := window.io.address
  descriptor.enable(0) := window.io.valid && !window.io.padding
  descriptor.laneValid(0) := window.io.valid
  descriptor.first := window.io.first
  descriptor.endGroup := window.io.endGroup
  descriptor.last := window.io.last
  handler.io.read.request := descriptor
  val read = handler.io.read.out
  window.io.advance := handler.io.read.advance

  val conv = Module(new Conv(1, 2, 4, 4, 2, 1, 0, weightFile, biasFile))
  conv.io.in <> read
  io.tapFire := read.fire
  io.inputAddress := RegEnable(window.io.address, handler.io.read.advance)
  io.tapData := read.bits.data(0)
  io.first := read.bits.first
  io.endGroup := read.bits.endGroup
  io.lastTap := read.bits.last

  // The handler owns actual A/B RAM; this observation mirror also checks unwritten gaps.
  val outputMemory = RegInit(VecInit(Seq.fill(32)((-1).S(32.W))))
  val done = RegInit(false.B)
  val writeAddress = window.io.outputAddress // The actual controller owns output ordering.
  handler.io.write.stream.valid := conv.io.out.valid && io.acceptOutput && !done
  handler.io.write.stream.bits.data(0) := conv.io.out.bits.data(0)
  handler.io.write.stream.bits.laneValid(0) := true.B
  handler.io.write.stream.bits.last := conv.io.out.bits.last
  handler.io.write.address := writeAddress
  conv.io.out.ready := io.acceptOutput && !done && handler.io.write.stream.ready
  io.outputValid := conv.io.out.valid
  io.writeEnable := conv.io.out.fire
  io.outputChannel := writeAddress / 16.U
  io.writeAddress := writeAddress
  io.writeData := conv.io.out.bits.data(0)
  io.done := done
  io.inspectData := outputMemory(io.inspectAddress)

  window.io.outputAdvance := conv.io.out.fire

  when(conv.io.out.fire) {
    assert(conv.io.out.bits.last === window.io.outputLast,
      "Final result must be channel 1 position 8")
    outputMemory(writeAddress) := conv.io.out.bits.data(0)
    when(conv.io.out.bits.last) { done := true.B }

  }
}

class ConvChannelAddressSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "1-to-2-channel convolution address ordering"

  private def hex(values: Seq[Int], bits: Int): Path = {
    val directory = Path.of("build", "conv-channel-address")
    Files.createDirectories(directory)
    val path = Files.createTempFile(directory, "parameter_", ".hex")
    val lines = values.map(v => (BigInt(v) & ((BigInt(1) << bits) - 1)).toString(16))
    Files.writeString(path, lines.mkString("\n") + "\n")
    path
  }

  it should "repeat input addresses for both filters and start the second output plane at 16" in {
    val weights = hex(Seq.fill(4)(1) ++ Seq.fill(4)(2), 8)
    val biases = hex(Seq(0, 0), 32)
    try {
      test(new ConvChannelAddressHarness(weights.toString, biases.toString))
        .withAnnotations(testutil.SimulationBackend.select(Seq(WriteVcdAnnotation))) { dut =>
          dut.clock.setTimeout(0)
          dut.io.in.valid.poke(false.B)
          dut.io.acceptOutput.poke(false.B)
          dut.io.inspectAddress.poke(0.U)
          dut.clock.step()
          for (value <- 0 until 16) {
            dut.io.in.valid.poke(true.B)
            dut.io.in.bits.data(0).poke(value.S)
            dut.io.in.bits.laneValid(0).poke(true.B)
            dut.io.in.bits.last.poke((value == 15).B)
            dut.io.in.ready.expect(true.B)
            dut.clock.step()
          }
          dut.io.in.valid.poke(false.B)

          val addresses = for (oc <- 0 until 2; oy <- 0 until 3; ox <- 0 until 3;
                               ky <- 0 until 2; kx <- 0 until 2)
            yield (oy + ky) * 4 + ox + kx
          val firstChannel = Seq(10, 14, 18, 26, 30, 34, 42, 46, 50)
          val expectedValues = firstChannel ++ firstChannel.map(_ * 2)
          val expectedWrites = (0 until 9) ++ (16 until 25)
          var taps = 0
          var writes = 0
          var cycles = 0
          while (!dut.io.done.peek().litToBoolean && cycles < 2000) {
            // Stall the writer periodically. Counters must not skip an output address.
            dut.io.acceptOutput.poke((cycles % 11 != 0).B)
            if (dut.io.tapFire.peek().litToBoolean) {
              assert(taps < addresses.size)
              dut.io.inputAddress.expect(addresses(taps).U)
              dut.io.tapData.expect(addresses(taps).S)
              dut.io.first.expect((taps % 4 == 0).B)
              dut.io.endGroup.expect((taps % 4 == 3).B)
              dut.io.lastTap.expect((taps == addresses.size - 1).B)
              taps += 1
            }
            if (dut.io.writeEnable.peek().litToBoolean) {
              assert(writes < expectedWrites.size)
              dut.io.outputChannel.expect((writes / 9).U)
              dut.io.writeAddress.expect(expectedWrites(writes).U)
              dut.io.writeData.expect(expectedValues(writes).S)
              writes += 1
            }
            dut.clock.step()
            cycles += 1
          }
          assert(cycles < 2000, "Convolution did not complete")
          assert(taps == 72 && writes == 18)
          dut.io.acceptOutput.poke(false.B)
          val stored = expectedWrites.zip(expectedValues).toMap
          for (address <- 0 until 32) {
            dut.io.inspectAddress.poke(address.U)
            dut.io.inspectData.expect(stored.getOrElse(address, -1).S)
          }
          // The gap 9..15 remains untouched; channel 1 starts after address 15.
          info("Verified 72 input taps and 18 writes: channel 0 at 0..8, channel 1 at 16..24")
        }
    } finally {
      Files.deleteIfExists(weights)
      Files.deleteIfExists(biases)
    }
  }
}
