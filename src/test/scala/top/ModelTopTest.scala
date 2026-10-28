package top

import chisel3._
import chiseltest._
import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorFlags}
import model._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import testutil.ReferenceUtils._
import testutil.TestUtils._

import java.nio.file.Files
import scala.util.Random

class ModelTopTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "ModelTop"

  private val modelName = sys.props.getOrElse("model", "simple_mnist_int8")
  private val repetitions = sys.props.get("tests").map(_.toInt).getOrElse(3)
  private val parallelism = sys.props.get("parallelism").map(_.toInt).getOrElse(1)

  private lazy val referenceVectors = {
    require(repetitions > 0, s"Expected a positive reference vector count, found $repetitions")
    require(parallelism > 0 && chisel3.util.isPow2(parallelism), "ModelTopTest requires power-of-two execution parallelism")

    validateReferences(modelName, repetitions)
    val model = ModelLoader.load(modelName)

    require(model.inputs.length == 1, "top.ModelTopTest currently expects one model input")
    require(model.outputs.length == 1, "top.ModelTopTest currently expects one model output")

    val inputShape = model.inputs.head.shape
    val outputShape = model.outputs.head.shape

    require(inputShape.nonEmpty && inputShape.head == 1, s"Expected input batch size 1, found ${inputShape.mkString("[", ", ", "]")}")
    require(outputShape.nonEmpty && outputShape.head == 1, s"Expected output batch size 1, found ${outputShape.mkString("[", ", ", "]")}")

    val inputElements = inputShape.tail.product
    val outputElements = outputShape.tail.product

    val inputRepresentation = inputFormat(model)
    val outputRepresentation = outputFormat(model)

    val vectorDirectory = testutil.TestUtils.vectorDirectory(modelName)
    info(s"Model reference source: $referenceSource; vectors: $vectorDirectory")

    require(Files.exists(vectorDirectory), s"Reference vector directory not found: $vectorDirectory\n" + "Generate the vectors before running this test.")

    Vector.tabulate(repetitions) { testIndex =>
      val indexString = f"$testIndex%03d"

      val inputPath = vectorDirectory.resolve(s"input_$indexString.hex")

      val outputPath = vectorDirectory.resolve(s"output_$indexString.hex")

      require(Files.exists(inputPath), s"Reference input not found: $inputPath")
      require(Files.exists(outputPath), s"Reference output not found: $outputPath")

      withClue(s"Model $modelName, $inputPath -> $outputPath: ") {
        val input = readHex( inputPath, inputRepresentation.bits, inputRepresentation.signed)
        val expected =readHex( outputPath, outputRepresentation.bits, outputRepresentation.signed)

        input.length shouldBe inputElements
        expected.length shouldBe outputElements

        (inputPath, outputPath, input, expected)
      }
    }

  }

  it should "match the reference vectors through ping-pong execution" in {
    val vectors = referenceVectors
    val model = ModelLoader.load(modelName)
    test(new ModelTop(modelName, parallelism)).withAnnotations(testutil.SimulationBackend.select(Seq(
      //WriteVcdAnnotation,
      VerilatorBackendAnnotation,
      VerilatorFlags(Seq("--output-split", "5000", "--output-split-cfuncs", "5000"))
    ))) { dut =>

      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()

      for (((inputPath, outputPath, input, expected), vectorIndex) <- vectors.zipWithIndex) {
        // Softmax retains its scalar fallback. Bank conflicts and serial stage
        // overhead also preclude assuming P-fold scaling in the watchdog.
        val maxCycles = timeoutModelCycles(model, 1) * (if (parallelism == 1) 1L else 2L)
        val maxInputCycles = tensorTransferCount(input.size, parallelism) * 16L + 256L
        val clue = s"model=$modelName P=$parallelism schedule=unstressed vector=$vectorIndex $inputPath -> $outputPath"

        val inputCycles = sendTensor(dut.clock, dut.io.in, input, maxInputCycles, clue)
        val outputCycles = receiveTensor(dut.clock, dut.io.out, expected, maxCycles, s"$clue accepted_input_beats=${tensorTransferCount(input.size, parallelism)}")
        // The initial clock establishes the idle handshake state for the first transaction.
        val setupCycles = if (vectorIndex == 0) 1L else 0L
        val cycles = setupCycles + inputCycles + outputCycles

        info(s"Model output (${tensorTransferCount(expected.length, parallelism)} transfers)\nTest transaction cycles (including setup/input/output): $cycles at implemented P=$parallelism")
        dut.inferenceCycles.valid.expect(true.B)
        info(s"Hardware inference execution cycles: ${dut.inferenceCycles.bits.peek().litValue}")

        dut.io.out.valid.expect(false.B)
        // The retained P=1 path is immediately reusable. Banked execution may
        // backpressure the next input while canceling ownership and configuring
        // the next load; sendTensor observes that ordinary ready/valid boundary.
        if (parallelism == 1) dut.io.in.ready.expect(true.B)
      }
    }
    info(s"Checked ${vectors.size} reference vectors for $modelName")
  }

  // Retain existing baseline verification at other P values without extending stress scope.
  if (Set(1, 2, 4).contains(parallelism)) {
    it should s"preserve complete-model transactions through deterministic stalls and reset at P=$parallelism" in {
      val vectors = referenceVectors.map { case (_, _, input, expected) => (input, expected) }
      val model = ModelLoader.load(modelName)
      // Separate native simulation without VCD: stress clocks are never benchmark clocks.
      test(new ModelTop(modelName, parallelism)).withAnnotations(testutil.SimulationBackend.select(Seq(
        VerilatorBackendAnnotation
      ))) { dut =>
        dut.clock.setTimeout(0) // All stepping below is bounded, including load, holds and reset.
        val inputBeats = tensorTransferCount(vectors.head._1.size, parallelism)
        val outputBeats = tensorTransferCount(vectors.head._2.size, parallelism)
        val executionLimit = timeoutModelCycles(model, 1) * 2L + 4096L + outputBeats * 64L
        val loadLimit = inputBeats * 16L + 256L
        type Snapshot = (Vector[BigInt], Vector[Boolean], Boolean)
        def snapshot(port: interfaces.TensorStreamPort): Snapshot =
          (port.bits.data.map(_.peek().litValue).toVector,
            port.bits.laneValid.map(_.peek().litToBoolean).toVector, port.bits.last.peek().litToBoolean)

        for (seed <- Seq(0x5eedL + parallelism, 0xcafeL + parallelism)) {
          val random = new Random(seed)
          var phase = "initialize"
          var phaseCycles = 0L
          var budget = 16L
          var sent = 0
          var received = 0
          var finals = 0
          var heldInput = Option.empty[Snapshot]
          var heldOutput = Option.empty[Snapshot]
          var inputBubbles = 0
          var inputWaits = 0
          var heldFinalCycles = 0
          var completed = 0

          def context: String =
            s"model=$modelName P=$parallelism schedule=seed-$seed phase=$phase " +
              s"cycles=$phaseCycles limit=$budget accepted_input_beats=$sent/$inputBeats " +
              s"accepted_output_beats=$received/$outputBeats final_markers=$finals " +
              s"in{${tensorPortState(dut.io.in)}} out{${tensorPortState(dut.io.out)}}"
          def begin(name: String, limit: Long): Unit = {
            phase = name; phaseCycles = 0; budget = limit
          }
          def step(n: Int = 1): Unit = {
            assert(n > 0 && phaseCycles + n <= budget, s"Progress timeout: $context next_step=$n")
            val inValid = dut.io.in.valid.peek().litToBoolean
            val outValid = dut.io.out.valid.peek().litToBoolean
            val inReady = dut.io.in.ready.peek().litToBoolean
            val outReady = dut.io.out.ready.peek().litToBoolean
            val outLast = outValid && outReady && dut.io.out.bits.last.peek().litToBoolean
            heldInput.foreach(old => assert(inValid && snapshot(dut.io.in) == old, s"Stalled input changed: $context"))
            heldOutput.foreach(old => assert(outValid && snapshot(dut.io.out) == old, s"Stalled output changed: $context"))
            heldInput = if (inValid && !inReady) Some(snapshot(dut.io.in)) else None
            heldOutput = if (outValid && !outReady) Some(snapshot(dut.io.out)) else None
            // Batched computation cannot accept a beat. Outputs stay backpressured;
            // existing verification assertions also check stability on every clock.
            assert(n == 1 || (!inValid && !outReady), s"Unsafe batched step: $context")
            if (inValid && !inReady) inputWaits += n
            dut.clock.step(n)
            phaseCycles += n
            if (inValid && inReady) sent += 1
            if (outValid && outReady) {
              received += 1
              if (outLast) finals += 1
            }
          }
          def noOutput(): Unit = assert(!dut.io.out.valid.peek().litToBoolean, s"Unexpected/stale output: $context")
          def resetAndCheck(label: String): Unit = {
            begin(s"reset-$label", 32L)
            dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
            heldInput = None; heldOutput = None
            // Reset explicitly cancels the old stable-valid obligation.
            dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
            dut.inferenceCycles.valid.expect(false.B)
            dut.inferenceCycles.bits.expect(0.U)
            phaseCycles += 2
            sent = 0; received = 0; finals = 0
            dut.io.out.ready.poke(true.B)
            for (_ <- 0 until 13) { noOutput(); step() }
            dut.io.out.ready.poke(false.B)
          }
          def load(input: Seq[BigInt], offered: Boolean = false, count: Int = inputBeats): Unit = {
            begin("load", loadLimit)
            sent = 0; received = 0; finals = 0
            dut.io.out.ready.poke(true.B)
            for (beat <- 0 until count) {
              // An early-offered next request must remain valid/stable until accepted.
              if (!(offered && beat == 0)) {
                dut.io.in.valid.poke(false.B)
                for (_ <- 0 until random.nextInt(4)) { noOutput(); step(); inputBubbles += 1 }
              }
              pokeTensorTransfer(dut.io.in, input, beat)
              dut.io.in.valid.poke(true.B)
              while (!dut.io.in.ready.peek().litToBoolean) { noOutput(); step() }
              noOutput(); step()
            }
            assert(sent == count, s"Input count mismatch: $context")
            dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
          }
          def drain(expected: Seq[BigInt], next: Option[Seq[BigInt]] = None,
                    abortFinal: Boolean = false): Unit = {
            begin(if (abortFinal) "drain-before-reset" else "drain", executionLimit)
            var measurement = Option.empty[BigInt]
            for (beat <- 0 until outputBeats) {
              // Batch only the initial computation. Later beats may need a fresh
              // synchronous read; single clocks avoid inflating each response by 1024.
              while (!dut.io.out.valid.peek().litToBoolean) {
                val remaining = budget - phaseCycles
                assert(remaining > 0, s"Progress timeout: $context")
                step(if (beat == 0) (remaining min 1024L).toInt else 1)
              }
              val last = beat == outputBeats - 1
              dut.inferenceCycles.valid.expect(true.B)
              if (measurement.isEmpty) measurement = Some(dut.inferenceCycles.bits.peek().litValue)
              dut.inferenceCycles.bits.expect(measurement.get.U)
              expectTensorTransfer(dut.io.out, expected, beat, context)
              if (last) next.foreach { input =>
                pokeTensorTransfer(dut.io.in, input, 0)
                dut.io.in.valid.poke(true.B)
              }
              val hold = (if (last) 37 else 17) + random.nextInt(9)
              for (_ <- 0 until hold) {
                dut.inferenceCycles.valid.expect(true.B)
                dut.inferenceCycles.bits.expect(measurement.get.U)
                expectTensorTransfer(dut.io.out, expected, beat, context)
                if (last && next.nonEmpty) {
                  assert(!dut.io.in.ready.peek().litToBoolean, s"Next inference accepted before final output: $context")
                }
                step()
                if (last) heldFinalCycles += 1
              }
              if (last && abortFinal) {
                assert(received == outputBeats - 1 && finals == 0, s"Aborted final beat was accepted: $context")
                return
              }
              expectTensorTransfer(dut.io.out, expected, beat, context)
              dut.io.out.ready.poke(true.B)
              step()
              dut.io.out.ready.poke(false.B)
            }
            assert(sent == inputBeats && received == outputBeats && finals == 1, s"Transaction count mismatch: $context")
            completed += 1
          }

          val (input0, expected0) = vectors.head
          val (input1, expected1) = vectors(1 % vectors.size)
          resetAndCheck("initial")
          if (inputBeats > 1) {
            load(input0, count = inputBeats / 2)
            resetAndCheck("partial-input")
          }
          load(input0)
          begin("active-computation-before-reset", 16L)
          // Fully loaded, no result accepted: reset aborts computation or pending responses.
          for (_ <- 0 until 8 + parallelism) {
            assert(!dut.io.in.ready.peek().litToBoolean, s"Model did not enter active execution: $context")
            step()
          }
          info(s"RESET seed=$seed P=$parallelism phase=active out_valid=${dut.io.out.valid.peek().litToBoolean}")
          resetAndCheck("active")
          load(input0); drain(expected0, next = Some(input1))
          load(input1, offered = true); drain(expected1, next = Some(input0))
          load(input0, offered = true); drain(expected0, abortFinal = true)
          resetAndCheck("held-final-response")
          load(input1); drain(expected1)
          begin("quiescence-after-completion", 32L)
          dut.io.out.ready.poke(true.B)
          for (_ <- 0 until 17) { noOutput(); step() }
          dut.io.out.ready.poke(false.B)
          assert(inputBubbles > 0 && inputWaits > 0 && heldFinalCycles >= 37 * 4 && completed == 3,
            s"Stress scenario was not exercised: $context bubbles=$inputBubbles waits=$inputWaits held_final=$heldFinalCycles completed=$completed")
          info(s"STRESS model=$modelName P=$parallelism seed=$seed completed=$completed " +
            s"input_bubbles=$inputBubbles input_waits=$inputWaits held_final_cycles=$heldFinalCycles " +
            s"output_elements=${expected0.size} partial_final=${expected0.size % parallelism != 0}; clocks excluded from benchmarks")
        }
      }
    }
  }
}
