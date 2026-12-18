package model

import chisel3._
import chisel3.stage.ChiselStage
import chiseltest._
import config.{NumericalPrecision, Profiling, Verification}
import control.{StorageLayout, Window}
import generator._
import interfaces._
import operators.Conv
import org.scalatest.flatspec.AnyFlatSpec
import java.nio.file.{Files, Paths}
import java.security.MessageDigest
import scala.collection.mutable
import testutil.TestUtils.{clampSigned, divideRoundEven, sendTensor, receiveTensor}

class ConvFeederHarness(p: Window, lanes: Int, weights: Vector[BigInt], biases: Vector[BigInt]) extends Module {
  val io = IO(Vec(lanes, new TraversalOperatorIO(1, 8, 32)))
  val delivery = Module(Profiling.withEnabled(true) { new ConvParameterDelivery(p, lanes, weights, biases) })
  val traffic = IO(Output(new ConvParameterTraffic(lanes)))
  traffic := delivery.traffic.get
  for(l <- 0 until lanes) {
    val core = Module(new Conv(p.taps))
    delivery.io.in(l) <> io(l).in
    core.io.in <> delivery.io.out(l)
    io(l).out <> core.io.out
    core.parameters := delivery.io.parameters(l)
  }
}

/** Test-only observation ports; production elaboration has no overlap counters. */
class ConvOverlapHarness(p: Window, lanes: Int, pipelineSnapshot: Boolean = false)
  extends control.BufferedConvControl(p, lanes, p.elements max 256, 8, StorageLayout.Packed, 8, pipelineSnapshot) {
  val probe = IO(Output(new Bundle {
    val capture = Bool()
    val pending = Bool()
    val ready = UInt(2.W)
    val refill = Bool()
    val issue = Bool()
    val index = UInt(chisel3.util.log2Ceil(p.taps max 2).W)
    val entry = Bool()
    val waiting = Bool()
  }))
  probe.capture := cache.io.snapshotWrite
  probe.issue := issueSnapshot
  probe.index := index
  probe.entry := prepareEntry
  probe.waiting := state === waitFree
  probe.pending := snapshotPending
  probe.ready := prepared.asUInt
  probe.refill := state === loadRow || state === waitRow
}

/** Gate a lane before it offers its first operand; all production acceptance
  * bookkeeping remains in BufferedConvStage. Used only by the stall test. */
class ConvLanePauseHarness(m: QuantizedModel, plan: StagePlan, lanes: Int, capacity: Int)
  extends BufferedConvStage(m, plan, lanes, capacity, 32, NumericalPrecision.fromSystemProperties, pipelining = true) {
  val pause = IO(Input(Bool()))
  cores(0).io.in.valid := currentValid && enabled(0) && !accepted(0) && !pause
  val replayPending = IO(Output(Bool()))
  replayPending := replayValid.getOrElse(false.B)
}

class ParallelConvSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "buffered output-channel scalar Conv execution"
  private val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
  private def values(n: Int): Vector[BigInt] = Vector.tabulate(n)(i => BigInt((i * 29 + 7) % 256 - 128))
  private val shapes = Seq(
    Window(2,3,5,7,3,1,1), // overlapping odd planes; row/channel crossings and partial P=4
    Window(3,3,5,7,2,2,0), // stride and packed destinations
    Window(2,5,3,3,3,1,0), // output strides cross several channels
    Window(1,2,1,1,1,1,0), // empty assignments, singleton ROMs/reductions
    Window(2,3,1,2,1,2,3), // entirely padded windows; no physical activation reads
    Window(2,6,7,9,2,3,1), // skipped rows and a partial channel group
    Window(2,3,2,3,5,2,3)) // kernel larger than input; multiple padded cache rows
  private def fixture(p: Window, tail: Boolean): QuantizedModel = {
    val dir = Paths.get(s"build/parallel-conv/fixtures/${p.inChannels}-${p.outChannels}-${p.height}-${p.width}-${p.kernelHeight}x${p.kernelWidth}-${p.strideY}x${p.strideX}-${p.padY}x${p.padX}")
    Files.createDirectories(dir)
    // Some channels intentionally share weights, but retain distinct biases.
    val w = Vector.tabulate(p.outChannels*p.taps)(i => values(p.taps*2)(i % (p.taps*2)))
    val b = Vector.tabulate(p.outChannels)(i => if(i%3==0) BigInt(Int.MaxValue) else if(i%3==1) BigInt(Int.MinValue) else BigInt(31-i*7))
    def parameter(name: String, v: Vector[BigInt], shape: Seq[Int], bits: Int): ParameterData = {
      val file = dir.resolve(name+".hex"); val mask = (BigInt(1)<<bits)-1
      Files.write(file,v.map(x => (x & mask).toString(16)).mkString("","\n","\n").getBytes("UTF-8"))
      ParameterData(name,file,shape,bits,true,1.0,0,v)
    }
    val weights=parameter("weight",w,Seq(p.outChannels,p.inChannels,p.kernelHeight,p.kernelWidth),8)
    val biases=parameter("bias",b,Seq(p.outChannels),32)
    def spec(d:ParameterData)=ParameterSpec(d.name,d.file.toString,d.shape,d.values.size,s"int${d.bits}",d.bits,true,1.0,0)
    val shape=Seq(p.outChannels,p.outputHeight,p.outputWidth)
    val conv=ConvNode("conv",q,spec(weights),spec(biases),AccumulatorSpec("int32",32,true,1.0),"sum",shape,
      ConvAttributes(Seq(1,1),1,Seq(p.kernelHeight,p.kernelWidth),Seq(p.padY,p.padX,p.padY,p.padX),Seq(p.strideY,p.strideX)))
    val nodes=if(tail) Seq(conv,ReLUNode("relu","sum","positive"),
      RequantizeNode("round","positive",q.copy(tensor="output",zeroPoint = -3),RequantizationParams(1.0/65536))) else Seq(conv)
    new QuantizedModel("conv_fixture","test",ParameterFormat("twos_complement",1),
      Seq(ModelPort("input",Seq(1,p.inChannels,p.height,p.width),"int8",None)),
      Seq(ModelPort(nodes.last.outputTensor,1+:shape,if(tail) "int8" else "int32",Some(nodes.last.outputTensor))),
      nodes,Map("input"->QuantizationParams(1.0,0,"int8")),Map("weight"->weights,"bias"->biases))
  }
  private def taps(p: Window, input: Seq[BigInt], o: Int): Vector[BigInt] = {
    val oy=o/p.outputWidth%p.outputHeight; val ox=o%p.outputWidth
    (for(ic <- 0 until p.inChannels; ky <- 0 until p.kernelHeight; kx <- 0 until p.kernelWidth) yield {
      val y=oy*p.strideY+ky-p.padY; val x=ox*p.strideX+kx-p.padX
      if(y>=0 && y<p.height && x>=0 && x<p.width) input((ic*p.height+y)*p.width+x) else BigInt(0)
    }).toVector
  }
  private def golden(m:QuantizedModel,p:Window,input:Seq[BigInt],tail:Boolean):Vector[BigInt] =
    Vector.tabulate(p.outputs) { o =>
      val c=o/(p.outputHeight*p.outputWidth)
      val sum=taps(p,input,o).zipWithIndex.map{ case(x,k)=>x*m.parameter("weight").values(c*p.taps+k) }.sum+m.parameter("bias").values(c)
      val raw=((sum+(BigInt(1)<<31)) & ((BigInt(1)<<32)-1))-(BigInt(1)<<31)
      if(tail) clampSigned(divideRoundEven(raw max BigInt(0),65536)-3,8) else raw
    }

  it should "drain architectural delivery and grouped Conv controls across consecutive inferences" in {
    val p = Window(2, 17, 3, 3, 3, 1, 1)
    val m = fixture(p, tail = true)
    test(Verification.withEnabled(true) {
      new BankedModelExecutor(m, 16, NumericalPrecision.fromSystemProperties,
        dualPortActivation = true, pipelining = true)
    }).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      assert(dut.architecturalPlan.controlGroupSize == 8)
      assert(dut.writeDelivery.nonEmpty)
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
      // Cancel with activation/replay work outstanding, then reload different data.
      sendTensor(dut.clock, dut.io.in, values(p.elements))
      dut.clock.step(24)
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
      for (run <- 0 until 2) {
        val input = values(p.elements).map(x => if (run == 0) x else -x - 1)
        sendTensor(dut.clock, dut.io.in, input)
        dut.clock.step(17)
        receiveTensor(dut.clock, dut.io.out, golden(m, p, input, true), 30000, "Grouped Conv")
        dut.clock.step(3)
      }
    }
  }

  it should "partition a 288-tap snapshot and hold every selection level on a replay stall" in {
    val p = Window(32, 32, 3, 3, 3, 1, 0)
    val plan = config.MemoryPipelining.replayPlan(true, 32, p.taps, 8)
    assert(plan.selection.depth == 3 && plan.snapshot.depth == 2)
    test(new memory.ConvWindowStorage(p, 4, 8, pipelineSnapshot = true, selection = plan.selection)) { dut =>
      dut.io.write.poke(false.B)
      dut.io.read.poke(false.B)
      dut.io.snapshotEntry.poke(true.B)
      dut.io.replayEntry.poke(true.B)
      dut.advance.get.poke(false.B)
      dut.io.snapshotWrite.poke(true.B)
      def data(i: Int) = ((i * 31 + i / 256) % 256 - 128).S
      for (i <- 0 until p.taps) {
        dut.io.snapshotIndex.poke(i.U)
        dut.io.snapshotData.poke(data(i))
        dut.clock.step()
      }
      dut.io.snapshotWrite.poke(false.B)
      dut.clock.step(plan.snapshot.depth)
      for (i <- 0 until p.taps + plan.selection.depth - 2) {
        dut.io.tap.poke((i % p.taps).U)
        dut.advance.get.poke(true.B)
        dut.clock.step()
        val out = i - plan.selection.depth + 2
        if (out >= 0) {
          dut.io.operand.expect(data(out))
          if (i % 13 == 0) {
            dut.advance.get.poke(false.B)
            dut.io.tap.poke(0.U)
            dut.clock.step(3)
            dut.io.operand.expect(data(out))
          }
        }
      }
    }
  }

  for (depth <- Seq(1, 2, 5)) {
    it should s"preserve enabled synchronous signed row-bank storage at depth=$depth" in {
      val lanes = 4
      val p = Window(1, 4, 3, lanes * depth, 3, 1, 1)
      test(new memory.ConvWindowStorage(p, lanes, 8)) { dut =>
        dut.io.write.poke(false.B); dut.io.read.poke(false.B)
        dut.io.writeSlot.poke(0.U); dut.io.writeWord.poke(0.U)
        dut.io.readSlot.poke(0.U); dut.io.readWord.poke(0.U); dut.io.readBank.poke(0.U)
        dut.io.snapshotWrite.poke(false.B); dut.io.snapshotEntry.poke(false.B)
        dut.io.replayEntry.poke(false.B); dut.io.snapshotIndex.poke(0.U)
        dut.io.snapshotData.poke(0.S); dut.io.tap.poke(0.U)
        val signed = Seq(-128, -1, 0, 127)
        for (bank <- 0 until lanes) {
          dut.io.writeMask(bank).poke(true.B); dut.io.writeData(bank).poke(signed(bank).S)
        }
        dut.clock.step()
        for (run <- 0 until 2) {
          // Reset flushes response selection, without initializing bank contents.
          dut.reset.poke(true.B); dut.clock.step(); dut.io.readData.expect(0.S)
          dut.reset.poke(false.B)
          for (slot <- 0 until 3; address <- 0 until depth) {
            dut.io.writeSlot.poke(slot.U); dut.io.writeWord.poke(address.U)
            dut.io.write.poke(true.B)
            for (bank <- 0 until lanes) {
              dut.io.writeMask(bank).poke(true.B)
              dut.io.writeData(bank).poke(signed((bank + address + slot + run) % 4).S)
            }
            dut.clock.step()
          }
          // Global write disable and per-bank masks must both retain contents.
          dut.io.write.poke(false.B)
          for (bank <- 0 until lanes) dut.io.writeData(bank).poke(42.S)
          dut.clock.step()
          dut.io.write.poke(true.B)
          for (bank <- 0 until lanes) dut.io.writeMask(bank).poke(false.B)
          dut.clock.step(); dut.io.write.poke(false.B)
          var previous = 0
          for (slot <- 0 until 3; address <- 0 until depth; bank <- 0 until lanes) {
            dut.io.read.poke(true.B); dut.io.readSlot.poke(slot.U)
            dut.io.readWord.poke(address.U); dut.io.readBank.poke(bank.U)
            dut.io.readData.expect(previous.S) // no combinational read bypass
            dut.clock.step()
            previous = signed((bank + address + slot + run) % 4)
            dut.io.readData.expect(previous.S)
          }
          dut.io.read.poke(false.B); dut.clock.step(); dut.io.readData.expect(0.S)
          // Repeated writes to one location; only the final enabled value returns.
          dut.io.writeSlot.poke(0.U); dut.io.writeWord.poke(0.U)
          dut.io.writeMask(0).poke(true.B); dut.io.write.poke(true.B)
          for (value <- signed) { dut.io.writeData(0).poke(value.S); dut.clock.step() }
          dut.io.write.poke(false.B); dut.io.read.poke(true.B)
          dut.io.readSlot.poke(0.U); dut.io.readWord.poke(0.U); dut.io.readBank.poke(0.U)
          dut.io.readData.expect(0.S); dut.clock.step(); dut.io.readData.expect(127.S)
          dut.io.read.poke(false.B); dut.reset.poke(true.B); dut.clock.step()
          dut.io.readData.expect(0.S); dut.reset.poke(false.B)
        }
      }
    }
  }

  it should "measure same-row snapshot initiation and acceptance-driven reuse" in {
    val p = Window(1, 8, 3, 8, 3, 1, 0)
    val lanes = 8
    test(Verification.withEnabled(true) { new ConvOverlapHarness(p, lanes) }) { dut =>
      dut.clock.setTimeout(0)
      dut.io.start.poke(false.B); dut.io.advance.poke(false.B)
      dut.io.read.ready.poke(true.B); dut.io.response.valid.poke(false.B)
      dut.io.response.bits.tag.poke(0.U)
      for (l <- 0 until lanes) {
        dut.io.response.bits.data(l).poke(0.S)
        dut.io.response.bits.laneValid(l).poke(false.B)
      }
      dut.clock.step()
      // Fast, slower, and aligned consumers; every run starts after reset.
      for (period <- Seq(1, 0, 2, 10, -1, 1)) {
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        val input = values(p.elements)
        val replies = mutable.Queue.empty[(Vector[BigInt], Vector[Boolean])]
        val starts = mutable.ArrayBuffer.empty[Int]
        val completions = mutable.ArrayBuffer.empty[Int]
        val replayStarts = mutable.ArrayBuffer.empty[Int]
        val releases = mutable.ArrayBuffer.empty[Int]
        val lastRelease = Array(-1, -1)
        var tick = 0; var received = 0; var idle = 0
        dut.io.start.poke(true.B); dut.clock.step(); dut.io.start.poke(false.B)
        while (!dut.io.drained.peek().litToBoolean && tick < 2000 && !(period == -1 && releases.nonEmpty)) {
          val reply = replies.headOption
          dut.io.response.valid.poke(reply.nonEmpty.B)
          for (l <- 0 until lanes) {
            dut.io.response.bits.data(l).poke(reply.map(_._1(l)).getOrElse(BigInt(0)).S)
            dut.io.response.bits.laneValid(l).poke(reply.exists(_._2(l)).B)
          }
          val valid = dut.io.valid.peek().litToBoolean
          val accept = if (period <= 0) tick != 19 else period == 1 || tick % period == 0
          dut.io.advance.poke(accept.B)
          if (dut.probe.waiting.peek().litToBoolean) idle += 1
          if (dut.probe.issue.peek().litToBoolean && dut.probe.index.peek().litValue == 0) {
            val entry = if (dut.probe.entry.peek().litToBoolean) 1 else 0
            if (starts.size >= 2) assert(lastRelease(entry) >= 0 && lastRelease(entry) < tick)
            starts += tick
          }
          if (dut.probe.capture.peek().litToBoolean && !dut.probe.issue.peek().litToBoolean)
            completions += tick
          if (valid) {
            val position = received / p.taps
            dut.io.position.expect(position.U); dut.io.tap.expect((received % p.taps).U)
            dut.io.operand.expect(taps(p, input, position)(received % p.taps).S)
            if (received % p.taps == 0 && replayStarts.size == position) replayStarts += tick
            if (accept) {
              if (received % p.taps == p.taps - 1) {
                releases += tick; lastRelease(position % 2) = tick
              }
              received += 1
            }
          }
          if (reply.nonEmpty && dut.io.response.ready.peek().litToBoolean) replies.dequeue()
          if (dut.io.read.valid.peek().litToBoolean) {
            val mask = dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
            val data = Vector.tabulate(lanes)(l => if(mask(l))
              input(dut.io.read.bits.address(l).peek().litValue.toInt) else BigInt(0))
            replies.enqueue((data, mask))
          }
          dut.clock.step(); tick += 1
        }
        if (period == -1) {
          // Cancel immediately after a release, while the next capture/replay
          // handover is pending. The following run must use fresh ownership.
          dut.reset.poke(true.B); dut.io.valid.expect(false.B); dut.clock.step()
        } else {
          assert(received == p.outputWidth * p.taps && replies.isEmpty)
          assert(starts.size == p.outputWidth && completions.zip(starts).forall { case(c, s) => c-s == 9 })
          if (period == 1) assert(starts.sliding(2).forall(x => x(1)-x(0) == 10))
          if (period == 0) assert(completions.toSet.intersect(releases.toSet).nonEmpty)
        }
        info(s"HANDOVER period=$period starts=${starts.mkString(",")} complete=${completions.mkString(",")} replay=${replayStarts.mkString(",")} release=${releases.mkString(",")} wait_free=$idle")
      }
    }
  }

  it should "pipeline snapshot reads and cancel partial or just completed snapshots on reset" in {
    val p = Window(1, 5, 3, 3, 3, 1, 0)
    val lanes = 4
    test(new control.BufferedConvControl(p, lanes, 64, 8, StorageLayout.Packed, 8)) {
      dut =>
        case class Reply(data: Vector[BigInt], mask: Vector[Boolean], due: Int)
        dut.clock.setTimeout(0)
        dut.io.start.poke(false.B); dut.io.advance.poke(false.B)
        dut.io.read.ready.poke(false.B); dut.io.response.valid.poke(false.B)
        dut.io.response.bits.tag.poke(0.U)
        for (l <- 0 until lanes) {
          dut.io.response.bits.data(l).poke(0.S)
          dut.io.response.bits.laneValid(l).poke(false.B)
        }
        dut.clock.step()
        // Reset with a response pending, at final response capture, and on the
        // first replay clock. Every restart uses different signed input data.
        for ((cancel, run) <- Seq(5, 10, 11, -1, -1).zipWithIndex) {
          val input = values(p.elements).map(x => if (run % 2 == 0) x else -x - 1)
          val replies = mutable.Queue.empty[Reply]
          dut.io.start.poke(true.B); dut.clock.step(); dut.io.start.poke(false.B)
          var tick = 0; var finalRefill = -1; var received = 0
          var firstReplay = -1
          while (tick < 300 && !dut.io.drained.peek().litToBoolean &&
            !(cancel >= 0 && finalRefill >= 0 && tick - finalRefill == cancel)) {
            dut.io.read.ready.poke((tick % 5 != 1).B)
            val reply = replies.headOption.filter(_.due <= tick)
            dut.io.response.valid.poke(reply.nonEmpty.B)
            for (l <- 0 until lanes) {
              dut.io.response.bits.data(l).poke(reply.map(_.data(l)).getOrElse(BigInt(0)).S)
              dut.io.response.bits.laneValid(l).poke(reply.exists(_.mask(l)).B)
            }
            val advance = tick % 4 == 0
            dut.io.advance.poke(advance.B)
            if (dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
              val mask = dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
              val data = Vector.tabulate(lanes)(l => if (mask(l))
                input(dut.io.read.bits.address(l).peek().litValue.toInt) else BigInt(0))
              replies.enqueue(Reply(data, mask, tick + 3))
            }
            if (reply.nonEmpty && dut.io.response.ready.peek().litToBoolean) {
              replies.dequeue()
              if (reply.get.data.head == input(6)) finalRefill = tick
            }
            if (dut.io.valid.peek().litToBoolean) {
              if (firstReplay < 0) {
                firstReplay = tick
                assert(firstReplay - finalRefill == p.taps + 2,
                  "nine requests plus final capture must take ten snapshot clocks")
              }
              dut.io.position.expect(0.U)
              dut.io.tap.expect((received % p.taps).U)
              dut.io.group.expect((received / p.taps).U)
              dut.io.operand.expect(input(received % p.taps).S)
              if (advance) received += 1
            }
            dut.clock.step(); tick += 1
          }
          if (cancel < 0) {
            assert(received == 2 * p.taps && replies.isEmpty)
            dut.io.drained.expect(true.B)
          } else assert(finalRefill >= 0 && tick - finalRefill == cancel)
          dut.reset.poke(true.B)
          dut.io.response.valid.poke(false.B)
          dut.io.valid.expect(false.B)
          dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.valid.expect(false.B)
        }
    }
  }

  for ((p, shape) <- Seq(Window(2, 5, 4, 5, 3, 1, 1), Window(1, 2, 4, 5, 2, 2, 0),
    Window(1, 5, 4, 3, 3, 1, 1)).zipWithIndex; pipeline <- Seq(false, true)) {
    it should s"overlap snapshot capture with stalled replay and reset ownership shape=$shape pipeline=$pipeline" in {
      val lanes = 4
      test(Verification.withEnabled(true) { new ConvOverlapHarness(p, lanes, pipeline) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        case class Reply(data: Vector[BigInt], mask: Vector[Boolean], due: Int)
        dut.clock.setTimeout(0)
        dut.io.start.poke(false.B); dut.io.advance.poke(false.B)
        dut.io.read.ready.poke(false.B); dut.io.response.valid.poke(false.B)
        dut.io.response.bits.tag.poke(0.U)
        for (l <- 0 until lanes) {
          dut.io.response.bits.data(l).poke(0.S)
          dut.io.response.bits.laneValid(l).poke(false.B)
        }
        dut.clock.step()
        val groups = (p.outChannels + lanes - 1) / lanes
        val positions = p.outputHeight * p.outputWidth
        // Abandon initial preparation, an outstanding next-window response,
        // and a completed next window waiting behind a stalled consumer.
        for ((abort, run) <- Seq("initial", "overlap", "full", "complete", "complete").zipWithIndex) {
          val input = values(p.elements).map(x => if (run % 2 == 0) x else -x - 1)
          val replies = mutable.Queue.empty[Reply]
          val reads = mutable.Set.empty[Int]
          dut.io.start.poke(true.B); dut.clock.step(); dut.io.start.poke(false.B)
          var tick = 0; var received = 0; var firstReplay = -1
          var overlap = 0; var full = 0; var refillOverlap = 0; var waiting = 0
          var canceled = false
          while (tick < 10000 && !dut.io.drained.peek().litToBoolean && !canceled) {
            val valid = dut.io.valid.peek().litToBoolean
            if (valid && firstReplay < 0) firstReplay = tick
            // Give preparation time to fill both entries while replay is held,
            // then alternate fast replay and stalls at arbitrary tap boundaries.
            val advance = firstReplay >= 0 && tick - firstReplay >= 60 && tick % 7 >= 2
            dut.io.advance.poke(advance.B)
            dut.io.read.ready.poke((tick % 9 >= 3).B)
            val reply = replies.headOption.filter(_.due <= tick)
            dut.io.response.valid.poke(reply.nonEmpty.B)
            for (l <- 0 until lanes) {
              dut.io.response.bits.data(l).poke(reply.map(_.data(l)).getOrElse(BigInt(0)).S)
              dut.io.response.bits.laneValid(l).poke(reply.exists(_.mask(l)).B)
            }
            val capture = dut.probe.capture.peek().litToBoolean
            val pending = dut.probe.pending.peek().litToBoolean
            val bothReady = dut.probe.ready.peek().litValue == 3
            if (valid && capture) overlap += 1
            if (valid && bothReady) { full += 1; assert(!capture) }
            if (valid && dut.probe.refill.peek().litToBoolean) refillOverlap += 1
            if (!valid && received > 0) waiting += 1
            canceled = (abort == "initial" && pending && !valid) ||
              (abort == "overlap" && pending && valid) || (abort == "full" && bothReady)
            if (!canceled) {
              if (dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
                val mask = dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
                val data = Vector.tabulate(lanes) { l =>
                  if (mask(l)) {
                    val a = dut.io.read.bits.address(l).peek().litValue.toInt
                    assert(a < input.size && !reads(a)); reads += a; input(a)
                  } else BigInt(0)
                }
                // Long refill delay allows replay to finish before preparation.
                replies.enqueue(Reply(data, mask, tick + 43 + tick % 5))
              }
              if (reply.nonEmpty && dut.io.response.ready.peek().litToBoolean) replies.dequeue()
              if (valid) {
                val position = received / (groups * p.taps)
                dut.io.position.expect(position.U)
                dut.io.group.expect((received / p.taps % groups).U)
                dut.io.tap.expect((received % p.taps).U)
                dut.io.operand.expect(taps(p, input, position)(received % p.taps).S)
                if (advance) received += 1
              }
              dut.clock.step(); tick += 1
            }
          }
          if (abort == "complete") {
            assert(received == positions * groups * p.taps && replies.isEmpty)
            assert(overlap > 0 && full > 0 && refillOverlap > 0 && waiting > 0)
            assert(reads.size == p.elements)
            info(s"SNAPSHOT-OVERLAP shape=$shape run=$run cycles=$tick capture_with_replay=$overlap both_ready=$full refill_with_replay=$refillOverlap replay_wait=$waiting")
          } else assert(canceled, s"Did not reach reset condition $abort")
          dut.reset.poke(true.B)
          dut.io.valid.expect(false.B)
          // A response held during reset must not republish an abandoned entry.
          dut.clock.step(2)
          dut.io.response.valid.poke(false.B); dut.reset.poke(false.B)
          dut.io.valid.expect(false.B); dut.probe.ready.expect(0.U)
        }
      }
    }
  }

  for ((lanes, tail) <- Seq(4 -> false, 16 -> true, 32 -> true)) {
  it should s"retain a partial lane broadcast across an independent lane stall P=$lanes tail=$tail" in {
    // P32 exercises a selected snapshot-selection/broadcast boundary, including
    // a partial final channel group. P4 retains the direct delivery path.
    val p = Window(if (lanes >= 16) 5 else 1, lanes + 1, 3, 5, 2, 1, 0)
    val m = fixture(p, tail); val schedulingPlan = SchedulingPlan.build(m); val plan = schedulingPlan.stages.head
    test(Verification.withEnabled(true) { new ConvLanePauseHarness(m, plan, lanes, 256 max schedulingPlan.capacity) })
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(0)
      dut.io.start.poke(false.B); dut.pause.poke(true.B)
      dut.io.read.ready.poke(true.B); dut.io.write.ready.poke(false.B)
      dut.io.response.valid.poke(false.B); dut.io.response.bits.tag.poke(0.U)
      for (l <- 0 until lanes) {
        dut.io.response.bits.data(l).poke(0.S); dut.io.response.bits.laneValid(l).poke(false.B)
      }
      dut.clock.step()
      // Retain both complete runs, then cancel a partial broadcast and restart.
      for (run <- 0 until 4) {
        val input = values(p.elements).map(x => if (run % 2 == 0) x else -x - 1)
        val expected = golden(m, p, input, tail)
        val replies = mutable.Queue.empty[(Int, Vector[BigInt], Vector[Boolean])]
        val seen = mutable.Set.empty[Int]
        var tick = 0; var partial = 0
        dut.pause.poke(true.B)
        dut.io.start.poke(true.B); dut.clock.step(); dut.io.start.poke(false.B)
        while (!dut.io.drained.peek().litToBoolean && tick < 10000 && (run != 2 || tick < 70)) {
          dut.pause.poke((tick < 100).B)
          dut.io.read.ready.poke((tick % 7 != 0).B)
          dut.io.write.ready.poke((tick >= 150 && tick % 11 >= 4).B)
          val reply = replies.headOption.filter(_._1 <= tick)
          dut.io.response.valid.poke(reply.nonEmpty.B)
          for (l <- 0 until lanes) {
            dut.io.response.bits.data(l).poke(reply.map(_._2(l)).getOrElse(BigInt(0)).S)
            dut.io.response.bits.laneValid(l).poke(reply.exists(_._3(l)).B)
          }
          if (dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
            val mask = dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
            val data = Vector.tabulate(lanes)(l => if (mask(l))
              input(dut.io.read.bits.address(l).peek().litValue.toInt) else BigInt(0))
            replies.enqueue((tick + 3, data, mask))
          }
          if (reply.nonEmpty && dut.io.response.ready.peek().litToBoolean) replies.dequeue()
          if (tick < 100) {
            dut.io.laneInput(0).expect(false.B)
            partial += dut.io.laneInput.drop(1).count(_.peek().litToBoolean)
            if (lanes >= 16 && partial > 0) dut.replayPending.expect(true.B)
          }
          if (dut.io.write.valid.peek().litToBoolean && dut.io.write.ready.peek().litToBoolean) {
            for (l <- 0 until lanes if dut.io.write.bits.enable(l).peek().litToBoolean) {
              val a = dut.io.write.bits.address(l).peek().litValue.toInt
              val o = plan.outputStorage match {
                case StorageLayout.Packed => a
                case StorageLayout.ChannelSpaced(block, stride) => a / stride * block + a % stride
              }
              assert(!seen(o)); seen += o
              dut.io.write.bits.data(l).expect(expected(o).S)
            }
          }
          dut.clock.step(); tick += 1
        }
        if (run == 2) {
          assert(seen.isEmpty)
          dut.io.drained.expect(false.B)
        } else assert(seen.toSet == expected.indices.toSet && replies.isEmpty)
        assert(partial == lanes - 1,
          "other lanes must accept tap zero exactly once while lane zero holds the broadcast")
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        dut.io.response.valid.poke(false.B)
      }
    }
  }
  }

  it should "gate buffered Conv telemetry independently of verification" in {
    val m = fixture(Window(2, 3, 5, 7, 3, 1, 1), true)
    for (verification <- Seq(false, true); profiling <- Seq(false, true)) {
      val circuit = (new ChiselStage).emitChirrtl(Verification.withEnabled(verification) {
        Profiling.withEnabled(profiling) {
          new BankedModelExecutor(m, 4, NumericalPrecision.fromSystemProperties)
        }
      }, Array("--target-dir", s"build/parallel-conv/gating/verify$verification-profile$profiling"))
      assert(circuit.contains("module BufferedConvStage"))
      for (marker <- Seq("StageMeasurements.scala", "STAGE-MEASURE", "PARAMETER-MEASURE",
        "DELIVERY-MEASURE", "output metrics", "output traffic", "output waitTraffic",
        "output parameterTraffic")) {
        assert(circuit.contains(marker) == profiling, s"$marker: verify=$verification profile=$profiling")
      }
      assert(circuit.contains("Destination written twice in tensor fill") == verification)
      assert(circuit.contains("Snapshot producer must own a free entry") == verification)
    }
  }

  it should "reconstruct uneven channel banks with invariant logical capacity" in {
    for(p <- Seq(1,2,4,8); c <- Seq(1,3,5,9); taps <- Seq(1,3,18)) {
      val w=values(c*taps); val b=values(c)
      val weights=ConvParameterBanks.partition(w,c,taps,p)
      val biases=ConvParameterBanks.partition(b,c,1,p)
      assert(weights.map(_.size).sum==w.size && biases.map(_.size).sum==b.size)
      for(ch <- 0 until c; k <- 0 until taps) assert(weights(ch%p)((ch/p)*taps+k)==w(ch*taps+k))
      for(ch <- 0 until c) assert(biases(ch%p)(ch/p)==b(ch))
    }
  }

  for ((p, lanes) <- Seq(
    Window(2, 3, 8, 12, 2, 3, 2, 1, 0, 0) -> 1,
    Window(2, 3, 12, 8, 3, 2, 1, 2, 0, 0) -> 4,
    Window(2, 3, 6, 9, 2, 3, 2, 1, 1, 2) -> 4)) {
    it should s"match raw rectangular convolution sums for $p at P=$lanes" in {
      val model = fixture(p, tail = false)
      test(new ModelExecutor(model, lanes)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B)
        dut.io.out.ready.poke(false.B)
        dut.clock.step()
        val input = values(p.elements)
        sendTensor(dut.clock, dut.io.in, input)
        receiveTensor(dut.clock, dut.io.out, golden(model, p, input, false), 100000, "Rectangular Conv")
      }
    }
  }

  for(lanes <- Seq(1,2,4,8,16); (p,i) <- shapes.zipWithIndex) {
    it should s"preserve exact reductions, wrapping, tails and repeated models case=$i P=$lanes" in {
      val m=fixture(p,tail=true)
      test(new ModelExecutor(m,lanes)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0); dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        for(run <- 0 until 2) {
          val input=values(p.elements).map(x => if(run==0) x else -x-1)
          sendTensor(dut.clock,dut.io.in,input)
          dut.clock.step(23)
          receiveTensor(dut.clock,dut.io.out,golden(m,p,input,true),100000,s"Conv case=$i P=$lanes")
          dut.clock.step(3)
        }
      }
    }
  }

  for(lanes <- Seq(2,4,8)) {
    it should s"retain separately stored Conv tails and restart P=$lanes" in {
      val p=Window(2,3,5,7,2,2,0); val m=fixture(p,true); val input=values(p.elements)
      test(new ModelExecutor(m,lanes,chainOperators=false)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0); dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        for(_ <- 0 until 2) {
          sendTensor(dut.clock,dut.io.in,input)
          receiveTensor(dut.clock,dut.io.out,golden(m,p,input,true),100000,s"Stored Conv P=$lanes")
          dut.clock.step(3)
        }
      }
    }

    it should s"broadcast parameters and arbitrate divergent taps with independent scalar stalls P=$lanes" in {
      val p=Window(2,3,3,5,2,1,1); val m=fixture(p,false)
      val input=values(p.elements); val expected=golden(m,p,input,false)
      test(Verification.withEnabled(true){new ConvFeederHarness(p,lanes,m.parameter("weight").values,m.parameter("bias").values)})
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        for(l <- 0 until lanes) { dut.io(l).in.valid.poke(false.B); dut.io(l).out.ready.poke(false.B) }
        dut.clock.step()
        for(run <- 0 until 2) {
          val assigned=Vector.tabulate(lanes)(l => (l until p.outputs by lanes).toVector)
          val operands=assigned.map(_.flatMap(o => taps(p,input,o)))
          val sent=Array.fill(lanes)(0); val received=Array.fill(lanes)(0); val held=Array.fill(lanes)(false)
          var tick=0; var broadcasts=0L; var waits=0L; var reads=0L
          val trace=MessageDigest.getInstance("SHA-256")
          while(received.sum<p.outputs && tick<20000) {
            val offered=Array.fill(lanes)(false)
            for(l <- 0 until lanes) {
              val valid=sent(l)<operands(l).size && (held(l) || (tick+l)%7!=0)
              offered(l)=valid
              val f=sent(l)%p.taps
              dut.io(l).in.valid.poke(valid.B)
              dut.io(l).in.bits.data(0).poke(operands(l).lift(sent(l)).getOrElse(BigInt(0)).S)
              dut.io(l).in.bits.laneValid(0).poke(true.B)
              dut.io(l).in.bits.first.poke((f==0).B); dut.io(l).in.bits.endGroup.poke((f==p.taps-1).B)
              dut.io(l).in.bits.last.poke((sent(l)==operands(l).size-1).B)
              dut.io(l).out.ready.poke(((l!=0 || tick>100) && (tick+3*l)%11>=4).B)
            }
            // Shared arbitration settles only after ALL lane inputs are driven.
            val events=(0 until lanes).map { l =>
              val output=if(dut.io(l).out.valid.peek().litToBoolean)
                s"${dut.io(l).out.bits.data(0).peek().litValue}:${dut.io(l).out.bits.last.peek().litToBoolean}" else "-"
              s"${dut.io(l).in.ready.peek().litToBoolean}:$output"
            }.mkString("|")
            val traffic=Seq(dut.traffic.weights,dut.traffic.biases,dut.traffic.broadcasts,dut.traffic.waits)
              .map(_.peek().litValue).mkString(":")
            trace.update((events+":"+traffic+"\n").getBytes("UTF-8"))
            for(l <- 0 until lanes) {
              held(l)=offered(l) && !dut.io(l).in.ready.peek().litToBoolean
              if(offered(l) && !held(l)) sent(l)+=1
              if(dut.io(l).out.valid.peek().litToBoolean) {
                dut.io(l).out.bits.data(0).expect(expected(assigned(l)(received(l))).S)
                dut.io(l).out.bits.last.expect((received(l)==assigned(l).size-1).B)
                if(dut.io(l).out.ready.peek().litToBoolean) received(l)+=1
              }
            }
            if(tick==100) assert(received(0)==0 && received.drop(1).sum>0)
            broadcasts+=dut.traffic.broadcasts.peek().litValue.toLong
            waits+=dut.traffic.waits.peek().litValue.toLong
            reads+=dut.traffic.weights.peek().litValue.toLong
            dut.clock.step(); tick+=1
          }
          assert(received.toVector==assigned.map(_.size)); assert(sent.sum==p.outputs*p.taps)
          assert(broadcasts>0 && waits>0 && reads+broadcasts==p.outputs*p.taps)
          val fingerprint=trace.digest().map(b=>f"${b & 0xff}%02x").mkString
          info(s"CONV-PARAMETER-STRESS P=$lanes run=$run weights=$reads broadcasts=$broadcasts lane_waits=$waits cycles=$tick sha256=$fingerprint")
          // Live requests during reset must neither consume activations nor
          // issue parameter reads. The next run must still start cleanly.
          dut.reset.poke(true.B)
          for(l <- 0 until lanes) {
            dut.io(l).in.valid.poke(true.B)
            dut.io(l).out.ready.poke(true.B)
          }
          for(_ <- 0 until 2) {
            for(l <- 0 until lanes) dut.io(l).in.ready.expect(false.B)
            dut.traffic.weights.expect(0.U); dut.traffic.biases.expect(0.U)
            dut.traffic.broadcasts.expect(0.U); dut.traffic.waits.expect(0.U)
            dut.clock.step()
          }
          dut.reset.poke(false.B)
        }
      }
    }
  }

  for((lanes,channels,pad) <- (for(l <- Seq(2,4,8); pad <- Seq(0,1)) yield (l,5,pad)) ++
      Seq((16,1,1),(16,10,1),(64,32,1))) {
    it should s"align delayed spaced activation responses, held writes and reset cancellation P=$lanes C=$channels pad=$pad" in {
      val p=Window(3,channels,3,5,2,1,pad); val m=fixture(p,false)
      val plan=SchedulingPlan.build(m).stages.head.copy(inputStorage=StorageLayout.ChannelSpaced(15,21))
      val input=values(p.elements); val expected=golden(m,p,input,false)
      val capacity=plan.output.elements max 80
      test(new BankedStageScheduler(m,plan,lanes,capacity,32,NumericalPrecision.fromSystemProperties, readReservations = 8))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        case class Reply(data:Vector[BigInt],mask:Vector[Boolean],due:Int)
        dut.clock.setTimeout(0)
        dut.io.start.poke(false.B); dut.io.read.ready.poke(false.B); dut.io.write.ready.poke(false.B)
        dut.io.response.valid.poke(false.B); dut.io.response.bits.tag.poke(0.U)
        for(l <- 0 until lanes) { dut.io.response.bits.data(l).poke(0.S); dut.io.response.bits.laneValid(l).poke(false.B) }
        dut.clock.step()
        for(run <- 0 until 4) {
          dut.io.start.poke(true.B); dut.clock.step(); dut.io.start.poke(false.B)
          val replies=mutable.Queue.empty[Reply]; val seen=mutable.Set.empty[Int]
          var tick=0; var padding=0; val reads=mutable.Set.empty[Int]; var held=Option.empty[(Vector[BigInt],Vector[BigInt],Vector[Boolean],Boolean)]
          // Cancel once during refill and once with replay/results backpressured.
          val abortAt=if(run==0) 40 else 200
          while(!dut.io.drained.peek().litToBoolean && tick<30000 && (run>=2 || tick<abortAt)) {
            dut.io.read.ready.poke((tick%7!=1).B)
            val reply=replies.headOption.filter(_.due<=tick)
            dut.io.response.valid.poke(reply.nonEmpty.B)
            for(l <- 0 until lanes) {
              dut.io.response.bits.laneValid(l).poke(reply.exists(_.mask(l)).B)
              dut.io.response.bits.data(l).poke(reply.map(_.data(l)).getOrElse(BigInt(0)).S)
            }
            dut.io.write.ready.poke((tick>=200 && tick%13>=8).B)
            if(dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
              val mask=dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
              val data=Vector.tabulate(lanes){ l =>
                if(mask(l) && dut.io.read.bits.enable(l).peek().litToBoolean) {
                  val a=dut.io.read.bits.address(l).peek().litValue.toInt
                  assert(a%21<15 && a<57)
                  assert(!reads(a), s"Cached input address $a was fetched twice"); reads+=a
                  input(a/21*15+a%21)
                } else { if(mask(l)) padding+=1; dut.io.read.bits.padding(l).peek().litValue }
              }
              replies.enqueue(Reply(data,mask,tick+2+tick%9))
            }
            if(reply.nonEmpty && dut.io.response.ready.peek().litToBoolean) replies.dequeue()
            if(dut.io.write.valid.peek().litToBoolean) {
              val a=dut.io.write.bits.address.map(_.peek().litValue).toVector
              val d=dut.io.write.bits.data.map(_.peek().litValue).toVector
              val mask=dut.io.write.bits.enable.map(_.peek().litToBoolean).toVector
              val last=dut.io.write.bits.last.peek().litToBoolean
              held.foreach(v=>assert(v==((a,d,mask,last))))
              if(dut.io.write.ready.peek().litToBoolean) {
                assert(last==(seen.size+mask.count(identity)==p.outputs))
                assert(mask.drop(channels).forall(!_))
                for(l <- 0 until lanes if mask(l)) {
                  val physical=a(l).toInt
                  val o=plan.outputStorage match {
                    case StorageLayout.Packed => physical
                    case StorageLayout.ChannelSpaced(block,stride) =>
                      assert(physical%stride<block)
                      physical/stride*block+physical%stride
                  }
                  assert(o / (p.outputHeight * p.outputWidth) % lanes == l,
                    "Original channel lane ID must be preserved")
                  assert(!seen(o)); assert(d(l)==expected(o)); seen+=o
                }
                held=None
              } else held=Some((a,d,mask,last))
            } else assert(held.isEmpty)
            dut.clock.step(); tick+=1
          }
          if(run>=2) {
            assert(seen.toSet==expected.indices.toSet); assert(replies.isEmpty)
            assert(padding==0, "Padding is generated locally without activation reads")
            assert(reads.size==p.elements, "Every input pixel is loaded once across channel-group replay")
            dut.io.drained.expect(true.B)
          }
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.response.valid.poke(false.B)
        }
      }
    }
  }

  for(lanes <- Seq(1,2,4,8)) {
    it should s"measure Conv-heavy chained execution P=$lanes" in {
      val p=Window(3,8,9,11,3,1,1); val m=fixture(p,true)
      test(Verification.withEnabled(true){new LinearMetricsHarness(m,lanes)})
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0); dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        for(run <- 0 until 2) {
          val input=values(p.elements); val expected=golden(m,p,input,true)
          var tick=0; var sent=0; var received=0; var start=0; var stage=0
          while(received<expected.size && tick<100000) {
            dut.io.in.valid.poke((sent<input.size).B); dut.io.in.bits.last.poke((sent+lanes>=input.size).B)
            for(l <- 0 until lanes) {
              dut.io.in.bits.laneValid(l).poke((sent+l<input.size).B)
              dut.io.in.bits.data(l).poke(input.lift(sent+l).getOrElse(BigInt(0)).S)
            }
            dut.io.out.ready.poke(true.B)
            if(dut.io.status.stageStarted.peek().litToBoolean) start=tick
            if(dut.io.status.stageFinished.peek().litToBoolean) stage=tick-start
            if(sent<input.size && dut.io.in.ready.peek().litToBoolean) sent+=lanes
            if(dut.io.out.valid.peek().litToBoolean) {
              for(l <- 0 until lanes) {
                dut.io.out.bits.laneValid(l).expect((received+l<expected.size).B)
                if(received+l<expected.size) dut.io.out.bits.data(l).expect(expected(received+l).S)
              }
              dut.io.out.bits.last.expect((received+lanes>=expected.size).B); received+=lanes
            }
            dut.clock.step(); tick+=1
          }
          assert(received>=expected.size && stage>0)
          info(s"CONV-BENCH P=$lanes run=$run model=$tick stage=$stage")
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step(3)
        }
      }
    }
  }

  it should "elaborate only nonempty Conv chains and tails with unchanged scalar and dual-port activation banks" in {
    for(p <- Seq(2,4,8,16,32,64); channels <- Seq(1,3,p,p+1,32,64).distinct;
        dual <- (if(p<=8) Seq(false,true) else Seq(false))) {
      val w=Window(2,channels,3,5,2,1,0); val m=fixture(w,true)
      val plan=SchedulingPlan.build(m)
      // Count large-P compute chains without repeatedly constructing the global
      // crossbar. Existing small-P checks retain both complete fabric variants.
      val rtl=(new ChiselStage).emitChirrtl(Verification.withEnabled(false){
        if(p<=8) new BankedModelExecutor(m,p,NumericalPrecision.fromSystemProperties,dualPortActivation=dual)
        else new BankedStageScheduler(m,plan.stages.head,p,plan.capacity,plan.storageWidth,NumericalPrecision.fromSystemProperties, readReservations = 8)
      },
        Array("--target-dir",s"build/parallel-conv/structure/p${p}c${channels}dual$dual"))
      def count(name:String)=rtl.linesIterator.map(_.trim.split("\\s+")).count(f =>
        f.length>=4 && f(0)=="inst" && f(2)=="of" && f(3).matches(name+"(?:_[0-9]+)?"))
      val active = p min channels
      assert(count("Conv")==active && count("StageScheduler")==active && count("StoredConv")==0)
      assert(count("ReLU")==active && count("Requantize")==active)
      val laneIds = "inst lane_([0-9]+) of StageScheduler".r.findAllMatchIn(rtl).map(_.group(1).toInt).toVector
      assert(laneIds == (0 until active))
      assert("inst results_[0-9]+ of Queue".r.findAllIn(rtl).size == active)
      assert(count("ActivationBank")== (if(p<=8 && !dual) 2*p else 0))
      assert(count("DualPortRAM")== (if(p<=8 && dual) p else 0))
      assert(count("ParameterMemory")==2*(p min channels))
      assert(count("ParameterMemoryBank")==2*(p min channels))
      val depths=rtl.split("\n\n").filter(_.contains("defname = ParameterMemoryBank"))
        .flatMap(block => "parameter DEPTH = ([0-9]+)".r.findAllMatchIn(block).map(_.group(1).toInt)).sum
      assert(depths==channels*(w.taps+1)); assert(!rtl.contains("div(") && !rtl.contains("rem("))
    }
  }

  it should "retain exact pruned Conv execution with dual-port activation memory" in {
    val p=Window(2,3,3,5,2,1,1); val m=fixture(p,true)
    test(new BankedModelExecutor(m,16,NumericalPrecision.fromSystemProperties,dualPortActivation=true))
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.clock.setTimeout(0)
      dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
      for(run <- 0 until 2) {
        val input=values(p.elements).map(_+run)
        sendTensor(dut.clock,dut.io.in,input)
        dut.clock.step(40)
        receiveTensor(dut.clock,dut.io.out,golden(m,p,input,true),30000,"Pruned dual-port Conv")
        dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
      }
    }
  }

  it should "elaborate the MNIST channel and feature counts as 32, 58, 106 and 170 MACs" in {
    for ((p, expected) <- Seq((8,32),(16,58),(32,106),(64,170))) {
      // Synthetic, small spatial/reduction dimensions isolate replication from
      // trained artifacts. These are the production MNIST channel/feature counts.
      val counts = Seq(("Conv",32),("Conv",64),("Linear",128),("Linear",10)).zipWithIndex.map {
        case ((kind,outputs),index) =>
          val base=fixture(Window(1,outputs,1,1,1,1,0),true)
          val model=if(kind=="Conv") base else {
            val c=base.nodes.head.asInstanceOf[ConvNode]
            val linear=LinearNode("linear",c.input,c.weight.copy(shape=Seq(outputs,1)),c.bias,c.accumulator,
              c.outputTensor,Seq(outputs),LinearAttributes(1.0,1.0,1))
            new QuantizedModel("linear_counts",base.source,base.parameterFormat,
              Seq(ModelPort("input",Seq(1,1),"int8",None)),
              Seq(ModelPort("output",Seq(1,outputs),"int8",Some("output"))),
              linear +: base.nodes.tail,base.quantization,base.parameters)
          }
          val plan=SchedulingPlan.build(model)
          val circuit=(new ChiselStage).emitChirrtl(new BankedStageScheduler(model,plan.stages.head,p,
            plan.capacity,plan.storageWidth,NumericalPrecision.fromSystemProperties, readReservations = 8),
            Array("--target-dir",s"build/adaptive-parallelism-phase-b/structure/mnist-counts-p$p-stage$index"))
          val count=circuit.linesIterator.map(_.trim.split("\\s+")).count(f =>
            f.length>=4 && f(0)=="inst" && f(2)=="of" && f(3).matches(kind+"(?:_[0-9]+)?"))
          assert(count==(p min outputs))
          count
      }
      assert(counts.sum==expected)
      info(s"MNIST-DIMENSION-STRUCTURE P=$p MACs=${counts.mkString(",")} total=${counts.sum}")
    }
  }

  it should "emit P=64 Conv RTL with only channels 0 through 31 and no empty-lane assertion" in {
    val p=Window(1,32,3,28,3,1,0); val m=fixture(p,true)
    val plan=SchedulingPlan.build(m)
    val rtl=(new ChiselStage).emitSystemVerilog(Verification.withEnabled(true) {
      new BufferedConvStage(m,plan.stages.head,64,plan.capacity,plan.storageWidth,NumericalPrecision.fromSystemProperties)
    },Array("--target-dir","build/adaptive-parallelism-phase-b/rtl/conv32-p64"))
    val ids="(?m)^  StageScheduler(?:_[0-9]+)? lane_([0-9]+) \\(".r.findAllMatchIn(rtl).map(_.group(1).toInt).toVector
    assert(ids==(0 until 32))
    assert(!rtl.contains("assert(1'h0)"), "No zero-work output assertion may reach RTL")
    assert(rtl.contains("assert("), "Active verification assertions must remain")
  }
}
