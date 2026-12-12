package model

import chisel3._
import chiseltest._
import config.{NumericalPrecision, Profiling, Verification}
import generator._
import interfaces._
import org.scalatest.flatspec.AnyFlatSpec
import testutil.TestUtils.{clampSigned, divideRoundEven}
import testutil.TestUtils.{sendTensor, receiveTensor}
import java.nio.file.Paths
import chisel3.stage.ChiselStage
import scala.collection.mutable

class ParallelExecutionSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "banked independent scalar execution"
  private def resultFixture(): (QuantizedModel, StagePlan) = {
    val out = QuantizedTensorSpec("rounded", "int8", 8, true, 1.0, -3)
    val rq = RequantizeNode("round", "input", out, RequantizationParams(1.5), 5)
    val relu = ReLUNode("relu", "rounded", "output")
    val m = new QuantizedModel("result_boundary", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", Seq(1, 12), "int32", None)),
      Seq(ModelPort("output", Seq(1, 12), "int8", Some("output"))), Seq(rq, relu),
      Map.empty, Map.empty)
    val input = TensorLayout(Seq(12), 32)
    val output = TensorLayout(Seq(12), 8)
    (m, StagePlan(0, Vector(PlannedNode(rq, input, output), PlannedNode(relu, output, output))))
  }

  it should "emit result registers only for selected Requantize nodes and actual replicas" in {
    val (m, stage) = resultFixture()
    for ((instances, enable, selected) <- Seq((32, true, true), (16, true, false),
      (32, false, false), (1, true, false))) {
      val planned = StageScheduler.resultPipelinePlan(stage, instances, enable)
      assert(planned.latency == (if (selected) 1 else 0))
      assert(planned.nodes.map(_._1) == Seq(0))
      val rtl = (new ChiselStage).emitChirrtl(new StageScheduler(m, stage, NumericalPrecision.Default,
        resultInstances = instances, pipelining = enable),
        Array("--target-dir", s"build/automatic-pipelining-v9-20261109/structure/result-$instances-$enable"))
      assert(rtl.contains("reg requantizeOutputValid :") == selected)
      assert(rtl.contains("reg requantizeOutputBits :") == selected)
    }
  }

  for (enable <- Seq(false, true)) {
    it should s"track elastic result delivery, final acceptance and cancellation pipelining=$enable" in {
      val (m, stage) = resultFixture()
      test(new StageScheduler(m, stage, NumericalPrecision.Default,
        resultInstances = 32, pipelining = enable)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        val values = Vector[BigInt](Int.MinValue, -1000, -128, -1, 0, 4, 5, 6, 7, 8, 127, Int.MaxValue)
        def golden(v: BigInt): BigInt = clampSigned(divideRoundEven((v - 5) * 3, 2) - 3, 8) max BigInt(0)
        def initialize(): Unit = {
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
          dut.io.control.start.poke(false.B)
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.out.valid.expect(false.B); dut.io.control.busy.expect(false.B)
          dut.io.control.start.poke(true.B); dut.clock.step(); dut.io.control.start.poke(false.B)
        }
        def drive(value: BigInt, last: Boolean): Unit = {
          dut.io.in.valid.poke(true.B); dut.io.in.bits.data(0).poke(value.S)
          dut.io.in.bits.laneValid(0).poke(true.B); dut.io.in.bits.last.poke(last.B)
          dut.io.in.bits.first.poke(false.B); dut.io.in.bits.endGroup.poke(false.B)
        }
        // Abort at every pipeline occupancy, including a held terminal packet.
        for (offset <- 0 to 4) {
          initialize()
          drive(127, true); dut.io.in.ready.expect(true.B); dut.clock.step()
          dut.io.in.valid.poke(false.B); dut.clock.step(offset)
          dut.io.control.busy.expect(true.B); dut.io.control.done.expect(false.B)
        }
        // Full stalls, bubbles, simultaneous drain/refill, then a stalled last.
        for (run <- 0 until 2) {
          initialize()
          val input = if (run == 0) values else values.reverse
          var sent = 0; var received = 0; var cycle = 0
          var held = Option.empty[(BigInt, Boolean, Boolean)]
          val inputTimes = mutable.ArrayBuffer.empty[Int]
          val outputTimes = mutable.ArrayBuffer.empty[Int]
          var finalStalls = 0
          var inputHeld = false
          while (received < input.size && cycle < 300) {
            dut.io.in.valid.poke(false.B)
            val present = sent < input.size && (run == 1 || inputHeld || cycle % 5 != 1)
            if (present) drive(input(sent), sent == input.size - 1)
            val terminal = dut.io.out.valid.peek().litToBoolean && dut.io.out.bits.last.peek().litToBoolean
            val ready = if (run == 1) true else cycle >= 9 && cycle % 7 >= 2 && (!terminal || finalStalls >= 4)
            dut.io.out.ready.poke(ready.B)
            dut.io.control.busy.expect(true.B)
            held.foreach { case (data, mask, last) =>
              dut.io.out.valid.expect(true.B); dut.io.out.bits.data(0).expect(data.S)
              dut.io.out.bits.laneValid(0).expect(mask.B); dut.io.out.bits.last.expect(last.B)
            }
            val valid = dut.io.out.valid.peek().litToBoolean
            dut.io.control.done.expect((valid && ready && terminal).B)
            if (valid) {
              dut.io.out.bits.data(0).expect(golden(input(received)).S)
              dut.io.out.bits.laneValid(0).expect(true.B)
              dut.io.out.bits.last.expect((received == input.size - 1).B)
              if (terminal && !ready) finalStalls += 1
            }
            held = if (valid && !ready) Some((dut.io.out.bits.data(0).peek().litValue,
              dut.io.out.bits.laneValid(0).peek().litToBoolean, terminal)) else None
            inputHeld = present && !dut.io.in.ready.peek().litToBoolean
            if (present && !inputHeld) { sent += 1; inputTimes += cycle }
            if (valid && ready) { received += 1; outputTimes += cycle }
            dut.clock.step(); cycle += 1
          }
          assert(received == input.size && sent == input.size)
          if (run == 0) assert(finalStalls >= 4)
          else {
            assert(outputTimes.head - inputTimes.head == (if (enable) 4 else 3))
            assert(outputTimes.sliding(2).forall(p => p(1) - p(0) == 1), "Result boundary must retain one packet/cycle")
          }
          dut.io.in.valid.poke(false.B); dut.io.control.busy.expect(false.B)
          dut.io.out.valid.expect(false.B); dut.clock.step(2)
        }
      }
    }
  }
  private val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
  it should "isolate shared requantization ready and retain the first stalled packet" in {
    class SkidHarness extends Module {
      val io = IO(new TensorStreamIO(1, 8, 8))
      io.out <> stream.TensorStream.skid(io.in)
    }
    test(new SkidHarness).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      def tick(x: Int, ready: Boolean, admit: Boolean, expected: Int): Unit = {
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.data(0).poke(x.S)
        dut.io.in.bits.laneValid(0).poke((x != 3).B)
        dut.io.in.bits.last.poke((x == 2).B)
        dut.io.out.ready.poke(ready.B)
        dut.io.in.ready.expect(admit.B)
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.data(0).expect(expected.S)
        dut.io.out.bits.laneValid(0).expect((expected != 3).B)
        dut.io.out.bits.last.expect((expected == 2).B)
        dut.clock.step()
      }
      tick(1, true, true, 1)
      tick(2, false, true, 2)
      tick(3, false, false, 2)
      tick(3, true, false, 2)
      tick(3, true, true, 3)
      tick(4, false, true, 4)
      dut.io.in.valid.poke(false.B)
      dut.reset.poke(true.B)
      dut.clock.step()
      dut.reset.poke(false.B)
      dut.io.out.valid.expect(false.B)
      tick(5, true, true, 5)
    }
  }

  it should "share requantizers across stages while keeping consecutive conversions independent" in {
    val shape = Seq(1, 1, 7)
    val wide = q.copy(tensor = "wide", bits = 16, dataType = "int16", zeroPoint = -5)
    val narrow = q.copy(tensor = "narrow", zeroPoint = 3)
    val nodes = Seq(
      RequantizeNode("expand", "input", wide, RequantizationParams(2.0), -2),
      RequantizeNode("reduce", "wide", narrow, RequantizationParams(0.25), -5),
      MaxPoolNode("pool", narrow, narrow.copy(tensor = "pooled"), shape,
        MaxPoolAttributes(Seq(1, 1), Seq(0, 0, 0, 0), Seq(1, 1))),
      RequantizeNode("scale", "pooled", q.copy(tensor = "scaled", zeroPoint = 7), RequantizationParams(1.5), 3),
      RequantizeNode("tail", "scaled", q.copy(tensor = "output"), RequantizationParams(2.0), 7))
    val model = new QuantizedModel("shared_requant", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", 1 +: shape, "int8", None)),
      Seq(ModelPort("output", 1 +: shape, "int8", Some("output"))), nodes,
      Map("input" -> QuantizationParams(1.0, -2, "int8")), Map.empty)
    val p = 2
    val plan = SchedulingPlan.build(model, chainOperators = true)
    val groups = RequantizeSharing.groups(plan.stages, p)
    assert(groups.map(_.map(s => (s.stage, s.lane, s.index))) == (for {
      lane <- 0 until p
      ordinal <- 0 until 2
    } yield Seq((0, lane, ordinal), (1, lane, ordinal + 1))))
    test(new BankedModelExecutor(model, p, NumericalPrecision.Default, chainOperators = true,
      dualPortActivation = true, pipelining = true)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      assert(dut.sharedRequantizers.size == 2 * p)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      val values = Seq(-128, -127, -9, -1, 3, 125, 127).map(BigInt(_))
      for (input <- Seq(values, values.reverse)) {
        val expected = input.map { x =>
          val reduced = divideRoundEven(x + 2, 2)
          val scaled = clampSigned(divideRoundEven(reduced * 3, 2) + 7, 8)
          clampSigned((scaled - 7) * 2, 8)
        }
        sendTensor(dut.clock, dut.io.in, input)
        receiveTensor(dut.clock, dut.io.out, expected, 1000, "shared requantization")
        dut.clock.step(3)
      }
    }
  }

  private def fixture(pool: Boolean, tiny: Boolean = false): QuantizedModel = {
    val shape = if (pool) Seq(3, 5, 7) else Seq(if (tiny) 1 else 257)
    val poolShape = Seq(3, 3, 7)
    val first: ModelNode = if (pool) MaxPoolNode("pool", q, q.copy(tensor = "first"), poolShape,
      MaxPoolAttributes(Seq(3, 2), Seq(1, 1, 1, 0), Seq(2, 1))) else ReLUNode("relu", "input", "first")
    val elements = if (pool) poolShape.product else shape.product
    val nodes = Seq(first,
      RequantizeNode("round", "first", q.copy(tensor = "rounded", zeroPoint = -3), RequantizationParams(0.5)),
      FlattenNode("view", "rounded", "flat", Seq(elements), FlattenAttributes(1)),
      TanhNode("tanh", q.copy(tensor = "flat", scale = 0.25, zeroPoint = -3),
        q.copy(tensor = "tanh", scale = 1.0 / 64, zeroPoint = 5), Seq(elements)),
      RequantizeNode("tail", "tanh", q.copy(tensor = "output", zeroPoint = -2), RequantizationParams(0.5), 5))
    new QuantizedModel("parallel_fixture", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", 1 +: shape, "int8", None)),
      Seq(ModelPort("output", Seq(1, elements), "int8", Some("output"))), nodes,
      Map("input" -> QuantizationParams(1.0, 0, "int8")), Map.empty)
  }
  private def expected(values: Seq[BigInt], pool: Boolean): Seq[BigInt] = {
    val first = if (pool) for (c <- 0 until values.size / 35; y <- 0 until 3; x <- 0 until 7) yield {
      (for (ky <- 0 until 3; kx <- 0 until 2) yield {
        val iy = y * 2 + ky - 1; val ix = x + kx - 1
        if (iy < 0 || iy >= 5 || ix < 0 || ix >= 7) BigInt(-128) else values(c * 35 + iy * 7 + ix)
      }).max
    } else values.map(_ max BigInt(0))
    first.map { v =>
      val rounded = clampSigned(divideRoundEven(v, 2) - 3, 8)
      val tanh = clampSigned(BigInt(math.round(math.tanh((rounded.toDouble + 3) * 0.25) * 64)) + 5, 8)
      clampSigned(divideRoundEven(tanh - 5, 2) - 2, 8)
    }
  }

  private def exercise(clock: Clock, io: ModelSchedulerIO, model: QuantizedModel, p: Int,
                       metrics: Option[ParallelSchedulerMetrics], pool: Boolean, stalls: Boolean,
                       chainOperators: Boolean = SchedulingPlan.chainingEnabled,
                       eliminateViews: Boolean = SchedulingPlan.viewsEnabled): Unit = {
    val plan = SchedulingPlan.build(model, chainOperators, eliminateViews)
    clock.setTimeout(0)
    io.in.valid.poke(false.B); io.out.ready.poke(false.B); clock.step()
    for (run <- 0 until 2) {
      val input = Vector.tabulate(plan.input.elements)(i => BigInt((i * 29 + run * 7) % 256 - 128))
      val golden = expected(input, pool)
      var cycles = 0; var sent = 0; var received = 0
      var started = Vector.empty[Int]; var finished = Vector.empty[Int]
      var heldInput = false
      var previousOutput = Option.empty[(Vector[BigInt], Vector[Boolean], Boolean)]
      val laneInputs = Array.fill[Long](p)(0); val laneOutputs = Array.fill[Long](p)(0)
      var conflicts = 0L; var readStalls = 0L; var writeStalls = 0L; var reads = 0L; var writes = 0L
      var stageStart = 0; var stageCycles = Vector.empty[Int]
      while (received < golden.size && cycles < 50000) {
        val valid = sent < input.size && (heldInput || !stalls || cycles % 7 != 3)
        io.in.valid.poke(valid.B)
        io.in.bits.last.poke((sent + p >= input.size).B)
        for (l <- 0 until p) {
          io.in.bits.data(l).poke(input.lift(sent + l).getOrElse(BigInt(0)).S)
          io.in.bits.laneValid(l).poke((sent + l < input.size).B)
        }
        io.out.ready.poke((!stalls || cycles % 13 >= 5).B)
        if (io.status.stageStarted.peek().litToBoolean) {
          val s = io.status.stage.peek().litValue.toInt
          assert(s == started.size && finished.size == started.size)
          started :+= s; stageStart = cycles
        }
        if (io.status.stageFinished.peek().litToBoolean) {
          val s = io.status.stage.peek().litValue.toInt
          assert(s == finished.size)
          finished :+= s; stageCycles :+= cycles - stageStart
          metrics.foreach { m =>
            m.drained.expect(true.B)
            m.enqueued.expect(plan.stages(s).output.elements.U)
            m.committed.expect(plan.stages(s).output.elements.U)
          }
        }
        metrics.foreach { m =>
          for (l <- 0 until p) {
            if (m.laneInput(l).peek().litToBoolean) laneInputs(l) += 1
            if (m.laneOutput(l).peek().litToBoolean) laneOutputs(l) += 1
          }
          if (m.readConflict.peek().litToBoolean) conflicts += 1
          if (m.readStall.peek().litToBoolean) readStalls += 1
          if (m.writeStall.peek().litToBoolean) writeStalls += 1
          reads += m.physicalReads.peek().litValue.toLong; writes += m.physicalWrites.peek().litValue.toLong
        }
        heldInput = valid && !io.in.ready.peek().litToBoolean
        if (valid && io.in.ready.peek().litToBoolean) sent += p
        val outValid = io.out.valid.peek().litToBoolean
        val data = io.out.bits.data.map(_.peek().litValue).toVector
        val mask = io.out.bits.laneValid.map(_.peek().litToBoolean).toVector
        val last = io.out.bits.last.peek().litToBoolean
        previousOutput.foreach { previous =>
          assert(outValid && previous == ((data, mask, last)), "Held tensor response changed")
        }
        previousOutput = if (outValid && !io.out.ready.peek().litToBoolean) Some((data, mask, last)) else None
        if (outValid) {
          assert(finished.size == plan.stages.size, "Output before stage commit barrier")
          assert(mask == Vector.tabulate(p)(l => received + l < golden.size))
          for (l <- 0 until p if mask(l)) assert(data(l) == golden(received + l), s"P=$p output ${received+l}: ${data(l)} != ${golden(received+l)}")
          assert(last == (received + p >= golden.size))
          if (io.out.ready.peek().litToBoolean) received += mask.count(identity)
        }
        clock.step(); cycles += 1
      }
      assert(received == golden.size && sent >= input.size, s"P=$p timed out after $cycles clocks")
      io.in.valid.poke(false.B); io.out.ready.poke(false.B)
      io.status.done.expect(true.B)
      assert(started == plan.stages.indices.toVector && finished == started)
      if (p > 1) {
        assert(laneOutputs.sum == plan.stages.map(_.output.elements).sum)
        assert(writes == plan.input.elements + plan.stages.map(_.output.elements).sum)
      }
      info(s"BENCH pool=$pool P=$p run=$run stalls=$stalls cycles=$cycles stage_cycles=$stageCycles inputs=${laneInputs.toVector} outputs=${laneOutputs.toVector} conflicts=$conflicts read_stalls=$readStalls write_stalls=$writeStalls physical_reads=$reads physical_writes=$writes")
      clock.step(3)
    }
  }

  for (p <- Seq(1, 2, 4, 8); pool <- Seq(false, true)) {
    it should s"preserve scalar chains and assigned windows with both stall schedules and repeated models at P=$p pool=$pool" in {
      val model = fixture(pool)
      if (p == 1) test(new ModelExecutor(model, p)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        for (stalls <- Seq(false, true)) {
          withClue(s"P=$p pool=$pool stalls=$stalls: ") {
            info(s"SCENARIO preserve scalar chains and assigned windows with stalls=$stalls and repeated models at P=$p pool=$pool")
            // Independent schedules begin from reset; exercise retains two consecutive inferences.
            dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
            dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
            exercise(dut.clock, dut.io, model, p, None, pool, stalls)
          }
        }
      } else test(Verification.withEnabled(true) {
        Profiling.withEnabled(true) { new BankedModelExecutor(model, p, NumericalPrecision.fromSystemProperties) }
      }).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        for (stalls <- Seq(false, true)) {
          withClue(s"P=$p pool=$pool stalls=$stalls: ") {
            info(s"SCENARIO preserve scalar chains and assigned windows with stalls=$stalls and repeated models at P=$p pool=$pool")
            // Independent schedules begin from reset; exercise retains two consecutive inferences.
            dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
            dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
            exercise(dut.clock, dut.io, model, p, dut.metrics, pool, stalls)
          }
        }
      }
    }
  }
  for (dual <- Seq(false, true)) {
    it should s"preserve multiple automatic result cuts in one fused chain dual=$dual" in {
      val model = fixture(pool = false)
      val plan = SchedulingPlan.build(model)
      assert(plan.stages.size == 1)
      val selected = StageScheduler.resultPipelinePlan(plan.stages.head, 32, enable = true)
      assert(selected.nodes.size == 2 && selected.latency == 2)
      test(Verification.withEnabled(true) {
        Profiling.withEnabled(true) {
          new BankedModelExecutor(model, 32, NumericalPrecision.fromSystemProperties,
            dualPortActivation = dual, pipelining = true)
        }
      }).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        for (stalls <- Seq(false, true)) {
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          exercise(dut.clock, dut.io, model, 32, dut.metrics, pool = false, stalls = stalls)
        }
      }
    }
  }
  for (dual <- Seq(false, true); pool <- Seq(false, true)) {
    it should s"preserve registered stage control across stalls and repeated models at P=32 dual=$dual pool=$pool" in {
      val model = fixture(pool)
      test(Verification.withEnabled(true) {
        Profiling.withEnabled(true) {
          new BankedModelExecutor(model, 32, NumericalPrecision.fromSystemProperties,
            chainOperators = false, eliminateViews = false, dualPortActivation = dual, pipelining = true)
        }
      }).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        assert(dut.stageControlPlan.registered)
        for (stalls <- Seq(false, true)) {
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          exercise(dut.clock, dut.io, model, 32, dut.metrics, pool, stalls,
            chainOperators = false, eliminateViews = false)
        }
      }
    }
  }
  it should "cancel registered stage control on reset at launch read and held final output" in {
    val model = fixture(pool = false)
    class ObservedControls extends BankedModelExecutor(model, 32, NumericalPrecision.fromSystemProperties,
      chainOperators = false, eliminateViews = false, dualPortActivation = true, pipelining = true) {
      val acceptedRead = IO(Output(Bool()))
      val stageStarts = IO(Output(Vec(stages.size, Bool())))
      acceptedRead := fabric.io.read.fire
      stageStarts := VecInit(stages.map(_.io.start))
    }
    test(Verification.withEnabled(true) {
      Profiling.withEnabled(true) {
        new ObservedControls
      }
    }).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      assert(dut.stageControlPlan.registered)
      dut.clock.setTimeout(0)
      for (abort <- Seq("launch", "read", "output")) {
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B)
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        sendTensor(dut.clock, dut.io.in, Vector.tabulate(257)(i => BigInt(i * 17 % 256 - 128)))
        def reached: Boolean = abort match {
          case "launch" => dut.io.status.stageStarted.peek().litToBoolean
          case "read" => dut.acceptedRead.peek().litToBoolean
          case _ => dut.io.out.valid.peek().litToBoolean
        }
        var waited = 0
        while (!reached && waited < 10000) { dut.clock.step(); waited += 1 }
        assert(reached, s"Did not reach $abort reset point")
        if (abort == "output") {
          val data = dut.io.out.bits.data.map(_.peek().litValue)
          val mask = dut.io.out.bits.laneValid.map(_.peek().litToBoolean)
          val last = dut.io.out.bits.last.peek().litToBoolean
          for (_ <- 0 until 32) {
            dut.clock.step()
            dut.io.out.valid.expect(true.B)
            assert(dut.io.out.bits.data.map(_.peek().litValue) == data)
            assert(dut.io.out.bits.laneValid.map(_.peek().litToBoolean) == mask)
            assert(dut.io.out.bits.last.peek().litToBoolean == last)
          }
        } else dut.clock.step() // Capture the accepted launch/read before cancelling it.
        dut.reset.poke(true.B); dut.clock.step(2)
        dut.io.out.valid.expect(false.B)
        dut.stageStarts.foreach(_.expect(false.B))
        dut.reset.poke(false.B)
        exercise(dut.clock, dut.io, model, 32, dut.metrics, pool = false, stalls = true,
          chainOperators = false, eliminateViews = false)
      }
    }
  }
  it should "avoid injecting operands into empty lane assignments" in {
    val model = fixture(pool = false, tiny = true)
    test(Verification.withEnabled(true) {
      Profiling.withEnabled(true) { new BankedModelExecutor(model, 4, NumericalPrecision.fromSystemProperties) }
    })
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        exercise(dut.clock, dut.io, model, 4, dut.metrics, pool = false, stalls = true)
      }
  }

  for (p <- Seq(1, 2, 4, 8)) {
    it should s"hold addressed results while the banked write interface is saturated at P=$p" in {
      val model = fixture(pool = false)
      val plan = SchedulingPlan.build(model)
      test(Verification.withEnabled(true) {
        new BankedStageScheduler(model, plan.stages.head, p, plan.capacity, plan.storageWidth, NumericalPrecision.fromSystemProperties, readReservations = 8)
      }).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        val input = Vector.tabulate(257)(i => BigInt(i * 29 % 256 - 128))
        val golden = expected(input, pool = false)
        case class Reply(data: Vector[BigInt], mask: Vector[Boolean], due: Int)
        val replies = mutable.Queue.empty[Reply]
        val destinations = mutable.Set.empty[Int]
        var cycles = 0; var stalledWrites = 0
        var held = Option.empty[(Vector[BigInt], Vector[BigInt], Vector[Boolean], Boolean)]
        dut.io.start.poke(true.B); dut.io.read.ready.poke(false.B)
        dut.io.response.valid.poke(false.B); dut.io.write.ready.poke(false.B)
        dut.clock.step(); dut.io.start.poke(false.B)
        while ((!dut.io.drained.peek().litToBoolean || destinations.size < golden.size) && cycles < 10000) {
          dut.io.read.ready.poke((replies.size < 4 && cycles % 7 != 1).B)
          val returning = replies.headOption.filter(_.due <= cycles)
          dut.io.response.valid.poke(returning.nonEmpty.B); dut.io.response.bits.tag.poke(0.U)
          for (l <- 0 until p) {
            dut.io.response.bits.data(l).poke(returning.map(_.data(l)).getOrElse(BigInt(0)).S)
            dut.io.response.bits.laneValid(l).poke(returning.exists(_.mask(l)).B)
          }
          val responseFire = returning.nonEmpty && dut.io.response.ready.peek().litToBoolean
          dut.io.write.ready.poke((cycles >= 90 && cycles % 11 >= 7).B)
          if (dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
            val mask = dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
            val data = Vector.tabulate(p)(l => if (mask(l)) input(dut.io.read.bits.address(l).peek().litValue.toInt) else BigInt(0))
            replies.enqueue(Reply(data, mask, cycles + 2 + cycles % 3))
          }
          if (responseFire) replies.dequeue()
          val write = dut.io.write
          if (write.valid.peek().litToBoolean) {
            val address = write.bits.address.map(_.peek().litValue).toVector
            val data = write.bits.data.map(_.peek().litValue).toVector
            val mask = write.bits.enable.map(_.peek().litToBoolean).toVector
            val last = write.bits.last.peek().litToBoolean
            held.foreach(previous => assert(previous == ((address, data, mask, last))))
            if (write.ready.peek().litToBoolean) {
              assert(last == (destinations.size + mask.count(identity) == golden.size))
              for (l <- 0 until p if mask(l)) {
                val a = address(l).toInt
                assert(!destinations(a) && a < golden.size, "Duplicate or invalid output destination")
                assert(data(l) == golden(a), s"Address $a received ${data(l)}, expected ${golden(a)}")
                destinations += a
              }
              held = None
            } else { stalledWrites += 1; held = Some((address, data, mask, last)) }
          } else assert(held.isEmpty, "A stalled output packet was withdrawn")
          dut.clock.step(); cycles += 1
        }
        assert(destinations.toSet == golden.indices.toSet && replies.isEmpty && stalledWrites > 50)
        dut.io.drained.expect(true.B)
        info(s"WRITE-STALL P=$p destinations=${destinations.size} stalls=$stalledWrites clocks=$cycles")
      }
    }
  }

  for (p <- Seq(2, 4, 8)) {
    it should s"cancel outstanding lane responses and writes on reset then reload at P=$p" in {
      val model = fixture(pool = true)
      test(Verification.withEnabled(true) {
        Profiling.withEnabled(true) { new BankedModelExecutor(model, p, NumericalPrecision.fromSystemProperties) }
      })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          dut.clock.setTimeout(0)
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
          sendTensor(dut.clock, dut.io.in, Vector.fill(105)(BigInt(-42)))
          var waited = 0
          while (!dut.metrics.get.laneInput.map(_.peek().litToBoolean).contains(true) && waited < 100) {
            dut.clock.step(); waited += 1
          }
          assert(waited < 100)
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.out.valid.expect(false.B)
          dut.metrics.get.enqueued.expect(0.U); dut.metrics.get.committed.expect(0.U)
          exercise(dut.clock, dut.io, model, p, dut.metrics, pool = true, stalls = true)
        }
    }

    it should s"read packed Conv results through reshapes and final views at P=$p" in {
      val base = ModelLoader.loadFrom(Paths.get("src/test/resources/models/channel_address_int8/model.json"))
      val input = (0 until 16).map(i => BigInt(i % 7 - 3))
      val first = for (y <- 0 until 3; x <- 0 until 3)
        yield (for (ky <- 0 until 2; kx <- 0 until 2) yield input((y + ky) * 4 + x + kx)).sum
      val conv = first ++ first.map(_ * 2)
      for (kind <- Seq("within-channel", "across-channels", "final")) {
        val tail: Seq[ModelNode] = kind match {
          case "within-channel" => Seq(
            ReshapeNode("shape", "conv", "shape", Seq(1, 2, 1, 9), Seq(2, 1, 9), 0),
            MaxPoolNode("pool", q.copy(tensor = "shape"), q.copy(tensor = "output"), Seq(2, 1, 7),
              MaxPoolAttributes(Seq(1, 3), Seq(0, 0, 0, 0), Seq(1, 1))))
          case "across-channels" => Seq(
            ReshapeNode("shape", "conv", "shape", Seq(1, 1, 3, 6), Seq(1, 3, 6), 0),
            ReLUNode("positive", "shape", "positive"),
            MaxPoolNode("pool", q.copy(tensor = "positive"), q.copy(tensor = "output"), Seq(1, 3, 6),
              MaxPoolAttributes(Seq(1, 1), Seq(0, 0, 0, 0), Seq(1, 1))))
          case _ => Seq(FlattenNode("view", "conv", "output", Seq(18), FlattenAttributes(1)))
        }
        val shape = if (kind == "within-channel") Seq(2, 1, 7) else if (kind == "across-channels") Seq(1, 3, 6) else Seq(18)
        val golden = if (kind == "within-channel") conv.grouped(9).flatMap(_.sliding(3).map(_.max)).toVector
          else if (kind == "across-channels") conv.map(_ max BigInt(0)) else conv
        val model = new QuantizedModel("packed_parallel", base.source, base.parameterFormat, base.inputs,
          Seq(ModelPort("output", 1 +: shape, "int8", Some("output"))), base.nodes ++ tail, base.quantization, base.parameters)
        test(new ModelExecutor(model, p)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          dut.clock.setTimeout(0)
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
          for (_ <- 0 until 2) {
            sendTensor(dut.clock, dut.io.in, input)
            receiveTensor(dut.clock, dut.io.out, golden, 5000, s"$kind at P=$p")
            dut.clock.step(3)
          }
        }
      }
    }
    it should s"gather a view-only model without speculative stages at P=$p" in {
      val nodes = Seq(FlattenNode("view", "input", "output", Seq(13), FlattenAttributes(1)))
      val model = new QuantizedModel("only_view", "test", ParameterFormat("twos_complement", 1),
        Seq(ModelPort("input", Seq(1, 1, 13), "int8", None)),
        Seq(ModelPort("output", Seq(1, 13), "int8", Some("output"))), nodes,
        Map("input" -> QuantizationParams(1.0, 0, "int8")), Map.empty)
      test(new ModelExecutor(model, p)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        for (run <- 0 until 2) {
          val input = Vector.tabulate(13)(i => BigInt(i * 11 - 70 + run))
          sendTensor(dut.clock, dut.io.in, input)
          receiveTensor(dut.clock, dut.io.out, input, 1000, "View-only gather")
          dut.clock.step(3)
        }
      }
    }
  }

  it should "elaborate profiling state and diagnostics only with explicit profiling enabled" in {
    for (p <- Seq(1, 4); verification <- Seq(false, true); profiling <- Seq(false, true)) {
      val circuit = (new ChiselStage).emitChirrtl(Verification.withEnabled(verification) {
        Profiling.withEnabled(profiling) { new ModelExecutor(fixture(pool = false), p) }
      }, Array("--target-dir", s"build/profiling-cleanup/structure/p$p-verify$verification-profile$profiling"))
      assert(circuit.contains("StageMeasurements.scala") == profiling,
        "Profiling registers, arithmetic and printfs must be absent before FIRRTL optimization")
      for (marker <- Seq("STAGE-MEASURE", "LANE-MEASURE")) {
        assert(circuit.contains(marker) == profiling)
      }
      if (p > 1) {
        assert(circuit.contains("Destination written twice in tensor fill") == verification,
          "Verification-only duplicate-write checks must be independent of profiling")
        for (marker <- Seq("PARAMETER-MEASURE", "DELIVERY-MEASURE", "output metrics", "output traffic", "output waitTraffic")) {
          assert(circuit.contains(marker) == profiling, s"Unexpected $marker with profiling=$profiling")
        }
      }
      assert(circuit.contains("assert("), "Disabling profiling must retain verification assertions")
    }
  }

  it should "instantiate exactly 2P partitioned banks and P scalar chains without internal vector arithmetic" in {
    for (p <- Seq(2, 4, 8, 16)) {
      val circuit = (new ChiselStage).emitChirrtl(Verification.withEnabled(false) {
        new ModelExecutor(fixture(pool = true), p)
      }, Array("--target-dir", s"build/parallel-execution/structure/p$p"))
      def count(name: String): Int = circuit.linesIterator.map(_.trim.split("\\s+")).count { f =>
        f.length >= 4 && f(0) == "inst" && f(2) == "of" && f(3).matches(name + "(?:_[0-9]+)?")
      }
      assert(count("ActivationBank") == 2 * p)
      assert(count("MaxPool") == p && count("Tanh") == p && count("Requantize") == 2 * p)
      assert(count("TensorMemory") == 0 && count("StoredConv") == 0 && count("StoredLinear") == 0)
      val rows = "smem ram : SInt<8> \\[([0-9]+)\\]".r.findAllMatchIn(circuit).map(_.group(1).toInt).sum
      assert(rows == 105 + 63)
      assert(!circuit.contains("div(") && !circuit.contains("rem("))
    }
    for (p <- Seq(0, 3, 6)) intercept[IllegalArgumentException] {
      (new ChiselStage).emitChirrtl(new ModelExecutor(fixture(pool = false), p))
    }
  }

  it should "prune flat assignments for element-wise operators and materialized views while retaining scalar Softmax" in {
    for (n <- Seq(1,5,16,19)) {
      val nodes = Seq[ModelNode](
        ReLUNode("relu", "input", "output"),
        RequantizeNode("round", "input", q.copy(tensor="output"), RequantizationParams(0.5)),
        TanhNode("tanh", q, q.copy(tensor="output"), Seq(n)),
        FlattenNode("flat", "input", "output", Seq(n), FlattenAttributes(1)),
        ReshapeNode("shape", "input", "output", Seq(1,n), Seq(n), 0),
        SoftmaxNode("softmax", q, q.copy(tensor="output",scale=1.0/128), Seq(n), SoftmaxAttributes(0)))
      for (node <- nodes) {
        val model = new QuantizedModel("lane_fixture", "test", ParameterFormat("twos_complement",1),
          Seq(ModelPort("input",Seq(1,n),"int8",None)),
          Seq(ModelPort("output",Seq(1,n),"int8",Some("output"))), Seq(node),
          Map("input" -> QuantizationParams(1.0,0,"int8")), Map.empty)
        val plan = SchedulingPlan.build(model, eliminateViews=false)
        val active = if (node.isInstanceOf[SoftmaxNode]) 1 else n min 16
        assert(BankedStageScheduler.activeLaneIds(plan.stages.head,16) == (0 until active))
        val circuit = (new ChiselStage).emitChirrtl(new BankedStageScheduler(model,plan.stages.head,16,
          plan.capacity,plan.storageWidth,NumericalPrecision.fromSystemProperties, readReservations = 8),
          Array("--target-dir",s"build/adaptive-parallelism-phase-b/structure/${node.nodeType}-$n"))
        val ids = "inst lane_([0-9]+) of StageScheduler".r.findAllMatchIn(circuit).map(_.group(1).toInt).toVector
        assert(ids == (0 until active))
      }
    }
  }

  it should "assign pooling by all spatial outputs rather than channel count" in {
    val node = MaxPoolNode("pool",q,q.copy(tensor="output"),Seq(1,2,4),
      MaxPoolAttributes(Seq(2,2),Seq(0,0,0,0),Seq(1,1)))
    val model = new QuantizedModel("spatial_pool", "test",ParameterFormat("twos_complement",1),
      Seq(ModelPort("input",Seq(1,1,3,5),"int8",None)),
      Seq(ModelPort("output",Seq(1,1,2,4),"int8",Some("output"))),Seq(node),
      Map("input" -> QuantizationParams(1.0,0,"int8")),Map.empty)
    val plan = SchedulingPlan.build(model)
    assert(BankedStageScheduler.activeLaneIds(plan.stages.head,16) == (0 until 8))
    val circuit = (new ChiselStage).emitChirrtl(new ModelExecutor(model,16),
      Array("--target-dir","build/adaptive-parallelism-phase-b/structure/spatial-pool"))
    assert("inst lane_[0-9]+ of StageScheduler".r.findAllIn(circuit).size == 8)
    test(new ModelExecutor(model,16)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
      val input=Vector.tabulate(15)(i => BigInt(i-7))
      val expected=for(y <- 0 until 2; x <- 0 until 4)
        yield (for(ky <- 0 until 2; kx <- 0 until 2) yield input((y+ky)*5+x+kx)).max
      sendTensor(dut.clock,dut.io.in,input)
      dut.clock.step(30)
      receiveTensor(dut.clock,dut.io.out,expected,5000,"Spatial pooling with pruned lanes")
    }
  }

  it should "complete materialized Flatten and Reshape with five original lanes at P=16" in {
    val nodes=Seq(FlattenNode("flat","input","flat",Seq(5),FlattenAttributes(1)),
      ReshapeNode("shape","flat","shape",Seq(1,5),Seq(5),0),
      ReLUNode("relu","shape","output"))
    val model=new QuantizedModel("stored_views","test",ParameterFormat("twos_complement",1),
      Seq(ModelPort("input",Seq(1,5),"int8",None)),
      Seq(ModelPort("output",Seq(1,5),"int8",Some("output"))),nodes,
      Map("input" -> QuantizationParams(1.0,0,"int8")),Map.empty)
    test(new ModelExecutor(model,16,chainOperators=false,eliminateViews=false))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
      for (_ <- 0 until 2) {
        val input=Seq[BigInt](-128,-3,0,4,127)
        sendTensor(dut.clock,dut.io.in,input)
        dut.clock.step(50)
        receiveTensor(dut.clock,dut.io.out,input.map(_ max BigInt(0)),5000,"Materialized five-lane views")
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
      }
    }
  }
}
