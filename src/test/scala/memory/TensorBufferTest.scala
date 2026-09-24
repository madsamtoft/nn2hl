package memory

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.collection.mutable
import scala.util.Random

class TensorBufferTest extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "TensorBuffer"

  case class Beat(data: Vector[Int], laneValid: Vector[Boolean], last: Boolean)

  it should "preserve ordering and metadata under backpressure" in {
    val elements = 10
    val lanes = 4
    val dataWidth = 8
    val beatsPerTensor = (elements + lanes - 1) / lanes
    val random = new Random(42)

    val inputs = (0 until 20).flatMap { tensor =>
      (0 until beatsPerTensor).map { beat =>
        val firstElement = beat * lanes

        val laneValid = Vector.tabulate(lanes) { lane =>
          firstElement + lane < elements
        }

        val data = Vector.tabulate(lanes) { lane =>
          if (laneValid(lane)) {
            ((tensor * elements + firstElement + lane) % 255) - 127
          } else {
            0
          }
        }

        Beat(data, laneValid, beat == beatsPerTensor - 1)
      }
    }

    test(new TensorBuffer(elements, lanes, dataWidth)).withAnnotations(Seq(
      WriteVcdAnnotation,
      VerilatorBackendAnnotation
    )) { dut =>
      val unsent = mutable.Queue.empty[Beat]
      val expected = mutable.Queue.empty[Beat]

      unsent.enqueueAll(inputs)

      var pendingInput: Option[Beat] = None
      var cycles = 0
      val maxCycles = 5000

      dut.reset.poke(true.B)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)

      while (
        (unsent.nonEmpty ||
          pendingInput.nonEmpty ||
          expected.nonEmpty ||
          dut.io.out.valid.peek().litToBoolean) &&
          cycles < maxCycles
      ) {
        if (pendingInput.isEmpty && unsent.nonEmpty) {
          pendingInput = Some(unsent.dequeue())
        }

        pendingInput match {
          case Some(beat) =>
            dut.io.in.valid.poke(true.B)

            for (lane <- 0 until lanes) {
              dut.io.in.bits.data(lane).poke(beat.data(lane).S)
              dut.io.in.bits.laneValid(lane).poke(beat.laneValid(lane).B)
            }

            dut.io.in.bits.last.poke(beat.last.B)

          case None =>
            dut.io.in.valid.poke(false.B)
        }

        // Random consumer stalls. Once all input has been sent, always drain.
        val outputReady =
          random.nextBoolean() ||
            (unsent.isEmpty && pendingInput.isEmpty)

        dut.io.out.ready.poke(outputReady.B)

        val inputFire =
          dut.io.in.valid.peek().litToBoolean &&
            dut.io.in.ready.peek().litToBoolean

        val outputValid =
          dut.io.out.valid.peek().litToBoolean

        val outputFire =
          outputValid &&
            dut.io.out.ready.peek().litToBoolean

        // Check the oldest accepted beat whenever output is valid.
        // This also checks stability while ready is low.
        if (outputValid) {
          assert(expected.nonEmpty, "FIFO produced data that was never accepted")

          val beat = expected.front

          for (lane <- 0 until lanes) {
            dut.io.out.bits.data(lane).expect(beat.data(lane).S)
            dut.io.out.bits.laneValid(lane).expect(beat.laneValid(lane).B)
          }

          dut.io.out.bits.last.expect(beat.last.B)
        }

        if (outputFire) {
          expected.dequeue()
        }

        if (inputFire) {
          expected.enqueue(pendingInput.get)
          pendingInput = None
        }

        dut.clock.step()
        cycles += 1
      }

      assert(cycles < maxCycles, "TensorBuffer test timed out")
      assert(unsent.isEmpty)
      assert(pendingInput.isEmpty)
      assert(expected.isEmpty)
      dut.io.out.valid.expect(false.B)
    }
  }
}