package top

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import java.nio.file.{Files, Paths}
import java.nio.charset.StandardCharsets
import testutil.SimulationBackend

class InferenceCyclesSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "hardware inference cycle measurement"

  private class BoardHarness(name: String, p: Int, inputTable: Option[Seq[Int]] = None) extends Module {
    val io = IO(new Bundle {
      val rx = Input(Bool())
      val tx = Output(Bool())
      val resetPin = Input(Bool())
      val runClock = Input(Bool())
    })
    val design = Module(new FPGATop(name, p, clockFrequencyHz = 800, baudRate = 100, inputTable = inputTable))
    // Explicit pins let simulation assert reset before the first core edge,
    // matching Mini PLL startup without relying on implicit harness reset order.
    design.FPGA_CLK := (clock.asBool && io.runClock).asClock
    design.RESET := io.resetPin
    design.UART1_RX := io.rx
    io.tx := design.UART1_TX
  }

  // Disposable model data exercises the production loader and ModelTop, without
  // modifying saved artifacts, references or the production constructor.
  private def fixture(elements: Int, viewOnly: Boolean)(run: String => Unit): Unit = {
    Files.createDirectories(Paths.get("artifacts"))
    val directory = Files.createTempDirectory(Paths.get("artifacts"), "cycle-test-")
    def tensor(name: String): String =
      s"""{"tensor":"$name","type":"int8","bits":8,"signed":true,"scale":1.0,"zero_point":0}"""
    val node = if (viewOnly)
      """{"name":"view","type":"Flatten","input":"input","output":"output","attributes":{"axis":1}}"""
    else s"""{"name":"identity","type":"Requantize","input":${tensor("input")},
      "output":${tensor("output")},"requantization":{"scale":1.0}}"""
    val json = s"""{"name":"cycles","source":"test","parameter_format":{"encoding":"twos_complement","values_per_line":1},
      "inputs":[{"name":"input","shape":[1,$elements],"type":"int8"}],
      "outputs":[{"name":"output","tensor":"output","shape":[1,$elements],"type":"int8"}],
      "nodes":[$node],"quantization":{"input":{"scale":1.0,"zero_point":0,"type":"int8"}},"parameters":{}}"""
    val path = directory.resolve("model.json")
    Files.write(path, json.getBytes(StandardCharsets.UTF_8))
    try run(directory.getFileName.toString)
    finally { Files.deleteIfExists(path); Files.deleteIfExists(directory) }
  }

  for (p <- Seq(1, 2, 4); elements <- Seq(5, 17)) {
    it should s"freeze before output stalls, restart and cancel reset transactions for $elements elements P=$p" in {
      fixture(elements, viewOnly = false) { name =>
        test(new ModelTop(name, p)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
          dut.clock.setTimeout(10000)
          val values = (0 until elements).map(i => (i * 31 % 256) - 128)
          def reset(): Unit = {
            dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
            dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
            dut.inferenceCycles.valid.expect(false.B); dut.inferenceCycles.bits.expect(0.U)
            dut.clock.step(7)
            dut.inferenceCycles.valid.expect(false.B); dut.inferenceCycles.bits.expect(0.U)
          }
          def load(stalls: Boolean, packets: Int = (elements + p - 1) / p): Unit = {
            val old = dut.inferenceCycles.bits.peek().litValue
            for (packet <- 0 until packets) {
              dut.io.in.valid.poke(false.B)
              if (stalls) {
                dut.clock.step(3 + packet)
                // Partial tensor and host bubbles do not start a measurement.
                dut.inferenceCycles.bits.expect(old.U)
              }
              for (lane <- 0 until p) {
                dut.io.in.bits.data(lane).poke(values.lift(packet * p + lane).getOrElse(0).S)
                dut.io.in.bits.laneValid(lane).poke((packet * p + lane < elements).B)
              }
              dut.io.in.bits.last.poke(((packet + 1) * p >= elements).B)
              dut.io.in.valid.poke(true.B)
              while (!dut.io.in.ready.peek().litToBoolean) dut.clock.step()
              dut.clock.step()
            }
            dut.io.in.valid.poke(false.B)
          }
          def complete(stalls: Boolean): BigInt = {
            var waited = 0
            var observedActive = !dut.inferenceCycles.valid.peek().litToBoolean
            var completedBeforeOutput = false
            // Banked input acceptance precedes physical commit. Its previous
            // measurement can still be valid until the new start edge.
            while (!dut.io.out.valid.peek().litToBoolean && waited < 3000) {
              val before = dut.inferenceCycles.bits.peek().litValue
              val wasMeasured = dut.inferenceCycles.valid.peek().litToBoolean
              dut.clock.step(); waited += 1
              val after = dut.inferenceCycles.bits.peek().litValue
              val nowMeasured = dut.inferenceCycles.valid.peek().litToBoolean
              observedActive ||= !nowMeasured
              if (observedActive && nowMeasured && !dut.io.out.valid.peek().litToBoolean)
                completedBeforeOutput = true
              if (wasMeasured && !nowMeasured) assert(after == 0, "A new committed input must reset the count")
              else assert(after == before || after == before + 1, "Counter must advance one cycle at a time")
            }
            assert(waited < 3000, "Measurement completion watchdog")
            assert(observedActive, "New inference must start a fresh measurement")
            assert(completedBeforeOutput, "Measurement must finish before the first output read is available")
            dut.inferenceCycles.valid.expect(true.B)
            val captured = dut.inferenceCycles.bits.peek().litValue
            assert(captured > 0, "Executed stage must have an active measurement")
            // No output packet has been accepted, yet the whole tensor is computed.
            for (packet <- 0 until (elements + p - 1) / p) {
              while (!dut.io.out.valid.peek().litToBoolean) dut.clock.step()
              for (_ <- 0 until (if (stalls) 23 else 1)) {
                dut.inferenceCycles.valid.expect(true.B)
                dut.inferenceCycles.bits.expect(captured.U)
                dut.clock.step()
              }
              for (lane <- 0 until p if packet * p + lane < elements)
                dut.io.out.bits.data(lane).expect(values(packet * p + lane).S)
              dut.io.out.bits.last.expect(((packet + 1) * p >= elements).B)
              dut.io.out.ready.poke(true.B); dut.clock.step(); dut.io.out.ready.poke(false.B)
            }
            dut.clock.step(19)
            dut.inferenceCycles.valid.expect(true.B); dut.inferenceCycles.bits.expect(captured.U)
            captured
          }
          reset()
          load(stalls = false); val baseline = complete(stalls = false)
          load(stalls = true); assert(complete(stalls = true) == baseline, "Transport stalls changed execution measurement")
          reset(); load(stalls = true, packets = 1); reset() // Incomplete input cancelled.
          load(stalls = false)
          var startWait = 0
          while (dut.inferenceCycles.bits.peek().litValue == 0 && startWait < 100) {
            dut.clock.step(); startWait += 1
          }
          assert(startWait < 100, "Inference never began counting before reset")
          dut.inferenceCycles.valid.expect(false.B)
          reset() // Active inference cancelled.
          load(stalls = true); complete(stalls = true)
          load(stalls = false)
          while (!dut.io.out.valid.peek().litToBoolean) dut.clock.step()
          dut.inferenceCycles.valid.expect(true.B)
          reset() // Completed tensor cancelled before drain.
          load(stalls = true); complete(stalls = true)
        }
      }
    }
  }

  for (p <- Seq(1, 2, 4)) {
    for (raw <- Seq(false, true)) {
      it should s"report the real ModelTop measurement through the FPGA UART wrapper raw=$raw at P=$p" in {
        fixture(5, viewOnly = false) { name =>
          val table = (0 until 256).map(i => (i * 73 + 129) & 255)
          test(new BoardHarness(name, p, if (raw) Some(table) else None)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
            dut.clock.setTimeout(10000)
            dut.io.rx.poke(true.B)
            dut.io.runClock.poke(false.B); dut.io.resetPin.poke(false.B); dut.clock.step()
            dut.io.resetPin.poke(true.B); dut.clock.step() // Async assertion before core clock.
            dut.io.runClock.poke(true.B); dut.clock.step(3)
            dut.io.resetPin.poke(false.B); dut.clock.step(10)
            def send(value: Int): Unit = {
              for (level <- Seq(false) ++ (0 until 8).map(i => ((value >> i) & 1) != 0) ++ Seq(true)) {
                dut.io.rx.poke(level.B); dut.clock.step(8)
              }
            }
            def receive(): Int = {
              var waited = 0
              while (dut.io.tx.peek().litToBoolean && waited < 2000) { dut.clock.step(); waited += 1 }
              assert(waited < 2000, "FPGA UART response watchdog")
              dut.clock.step(4); dut.io.tx.expect(false.B)
              var value = 0
              for (bit <- 0 until 8) {
                dut.clock.step(8)
                if (dut.io.tx.peek().litToBoolean) value |= 1 << bit
              }
              dut.clock.step(8); dut.io.tx.expect(true.B); dut.clock.step(4)
              value
            }
            val values = Seq(0x80, 0xff, 0, 1, 0x7f)
            var previous = Option.empty[BigInt]
            for (request <- 0 until 2) {
              for (value <- values) {
                if (request == 1) { dut.clock.step(29); dut.io.tx.expect(true.B) }
                send(value)
              }
              val output = Vector.fill(values.size)(receive())
              assert(output == (if (raw) values.map(table) else values), "FPGA UART changed the model output")
              val cycles = Vector.fill(8)(receive()).zipWithIndex.foldLeft(BigInt(0)) {
                case (count, (byte, index)) => count | (BigInt(byte) << (8 * index))
              }
              assert(cycles > 0, "FPGA UART must report its completed hardware measurement")
              previous.foreach(old => assert(cycles == old, "Input UART pauses changed inference cycles"))
              previous = Some(cycles)
              dut.clock.step(3) // Finish the last stop and return bridge ownership.
            }
            dut.clock.step(100); dut.io.tx.expect(true.B)
          }
        }
      }

    }

    it should s"capture simultaneous start/completion for a view-only model at P=$p" in {
      fixture(5, viewOnly = true) { name =>
        test(new ModelTop(name, p)).withAnnotations(SimulationBackend.select(Seq.empty)) { dut =>
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
          for (_ <- 0 until 2) {
            testutil.TestUtils.sendTensor(dut.clock, dut.io.in, Seq[BigInt](-128, -1, 0, 1, 127))
            while (!dut.io.out.valid.peek().litToBoolean) dut.clock.step()
            dut.inferenceCycles.valid.expect(true.B)
            val captured = dut.inferenceCycles.bits.peek().litValue
            dut.clock.step(31); dut.inferenceCycles.bits.expect(captured.U)
            testutil.TestUtils.receiveTensor(dut.clock, dut.io.out, Seq[BigInt](-128, -1, 0, 1, 127), 1000, "view cycles")
          }
        }
      }
    }
  }
}
