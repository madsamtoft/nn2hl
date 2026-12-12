package model

import chisel3._
import chisel3.stage.ChiselStage
import chiseltest._
import config.{NumericalPrecision, Profiling, Verification}
import control.StorageLayout
import generator._
import interfaces._
import org.scalatest.flatspec.AnyFlatSpec
import java.nio.file.{Files, Paths}
import scala.collection.mutable
import testutil.TestUtils.{clampSigned, divideRoundEven, sendTensor, receiveTensor}

class LinearMetricsHarness(model: QuantizedModel, p: Int) extends Module {
  val plan = SchedulingPlan.build(model)
  val io = IO(new ModelSchedulerIO(p, plan.input.bitWidth, plan.output.bitWidth, plan.stages.size))
  val metrics = IO(Output(new ParallelSchedulerMetrics(plan.capacity, p)))
  if (p == 1) {
    val executor = Module(new ModelExecutor(model, p))
    io <> executor.io
    metrics := 0.U.asTypeOf(metrics)
  } else {
    val executor = Module(Profiling.withEnabled(true) {
      new BankedModelExecutor(model, p, NumericalPrecision.fromSystemProperties)
    })
    io <> executor.io
    metrics := executor.metrics.get
  }
}

class LinearFeederHarness(k: Int, n: Int, p: Int, weights: Vector[BigInt], biases: Vector[BigInt]) extends Module {
  val io = IO(Vec(p, new TraversalOperatorIO(1, 8, 32)))
  for(l <- 0 until p) {
    val core = Module(new LaneLinear(k, LinearParameterBanks.partition(weights,n,k,p)(l),
      LinearParameterBanks.partition(biases,n,1,p)(l)))
    core.io <> io(l)
  }
}

class ParallelLinearSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "neuron-partitioned scalar Linear execution"
  private val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
  private def values(n: Int): Vector[BigInt] = Vector.tabulate(n)(i => BigInt((i * 29 + 7) % 256 - 128))
  private def fixture(k: Int, n: Int, tail: Boolean): QuantizedModel = {
    val dir = Paths.get(s"build/parallel-linear/fixtures/k${k}n$n")
    Files.createDirectories(dir)
    val w = values(k*n)
    val b = Vector.tabulate(n)(i => if (i % 3 == 0) BigInt(Int.MaxValue) else if (i % 3 == 1) BigInt(Int.MinValue) else BigInt(i*7-33))
    def parameter(name: String, v: Vector[BigInt], shape: Seq[Int], bits: Int): ParameterData = {
      val file = dir.resolve(name + ".hex")
      val mask = (BigInt(1) << bits) - 1
      Files.write(file, v.map(x => (x & mask).toString(16)).mkString("", "\n", "\n").getBytes("UTF-8"))
      ParameterData(name, file, shape, bits, true, 1.0, 0, v)
    }
    val weights = parameter("weight", w, Seq(n, k), 8)
    val biases = parameter("bias", b, Seq(n), 32)
    def spec(data: ParameterData) = ParameterSpec(data.name, data.file.toString, data.shape, data.values.size,
      s"int${data.bits}", data.bits, true, 1.0, 0)
    val linear = LinearNode("linear", q, spec(weights), spec(biases), AccumulatorSpec("int32", 32, true, 1.0),
      "sum", Seq(n), LinearAttributes(1.0, 1.0, 1))
    val nodes = if (tail) Seq(linear,
      RequantizeNode("round", "sum", q.copy(tensor="rounded", zeroPoint = -3), RequantizationParams(1.0/65536)),
      ReLUNode("relu", "rounded", "output")) else Seq(linear)
    new QuantizedModel("linear_fixture", "test", ParameterFormat("twos_complement", 1),
      Seq(ModelPort("input", Seq(1,k), "int8", None)),
      Seq(ModelPort(nodes.last.outputTensor, Seq(1,n), if (tail) "int8" else "int32", Some(nodes.last.outputTensor))),
      nodes, Map("input" -> QuantizationParams(1.0,0,"int8")), Map("weight"->weights,"bias"->biases))
  }
  private def golden(model: QuantizedModel, input: Seq[BigInt], tail: Boolean): Vector[BigInt] = {
    val w = model.parameter("weight"); val b = model.parameter("bias")
    Vector.tabulate(b.values.size) { o =>
      val sum = input.indices.map(k => input(k)*w.values(o*input.size+k)).sum + b.values(o)
      val raw = ((sum + (BigInt(1)<<31)) & ((BigInt(1)<<32)-1)) - (BigInt(1)<<31)
      if (tail) clampSigned(divideRoundEven(raw, 65536) - 3,8) max BigInt(0) else raw
    }
  }

  it should "share requantizers only on lanes with work in both the input and Linear stages" in {
    val base = fixture(7, 2, tail = true)
    val prepare = RequantizeNode("prepare", "input", q.copy(tensor = "prepared"), RequantizationParams(0.5))
    val linear = base.nodes.head.asInstanceOf[LinearNode].copy(input = prepare.output)
    val model = new QuantizedModel("partial_requant", base.source, base.parameterFormat, base.inputs, base.outputs,
      Seq(prepare, linear) ++ base.nodes.tail, base.quantization, base.parameters)
    val rtl = (new ChiselStage).emitChirrtl(new BankedModelExecutor(model, 4, NumericalPrecision.Default,
      chainOperators = true), Array("--target-dir", "build/parallel-linear/structure/shared-requant"))
    def instances(name: String): Int =
      (s"inst [^ ]+ of $name(?:_[0-9]+)? ").r.findAllIn(rtl).size
    assert(instances("SharedRequantize") == 2)
    assert(instances("Requantize") == 2)
    assert(instances("MAC") == 4)
  }

  it should "reconstruct every original parameter from uneven banks without padding" in {
    for (p <- Seq(1,2,4,8); k <- Seq(1,3,7); n <- Seq(1,2,4,7,9)) {
      val original = values(n*k)
      val banks = LinearParameterBanks.partition(original,n,k,p)
      assert(banks.map(_.size).sum == original.size)
      for (o <- 0 until n; f <- 0 until k) assert(banks(o%p)((o/p)*k+f) == original(o*k+f))
      val biases = LinearParameterBanks.partition(values(n),n,1,p)
      for (o <- 0 until n) assert(biases(o%p)(o/p) == values(n)(o))
    }
  }

  for(p <- Seq(2,4,8)) {
    it should s"keep parameter banks aligned with independently stalled scalar recipients P=$p" in {
      val k=5; val n=9; val m=fixture(k,n,tail=false)
      val input=values(k); val expected=golden(m,input,false)
      test(new LinearFeederHarness(k,n,p,m.parameter("weight").values,m.parameter("bias").values))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        for(l <- 0 until p) { dut.io(l).in.valid.poke(false.B); dut.io(l).out.ready.poke(false.B) }
        dut.clock.step()
        for(run <- 0 until 2) {
          val sent=Array.fill(p)(0); val received=Array.fill(p)(0); val held=Array.fill(p)(false)
          val assigned=Vector.tabulate(p)(l => (l until n by p).size)
          var tick=0
          while(received.sum<n && tick<5000) {
            for(l <- 0 until p) {
              val valid=sent(l)<assigned(l)*k && (held(l) || (tick+l)%5!=0)
              val f=sent(l)%k
              dut.io(l).in.valid.poke(valid.B)
              dut.io(l).in.bits.data(0).poke(input(f).S)
              dut.io(l).in.bits.laneValid(0).poke(true.B)
              dut.io(l).in.bits.first.poke((f==0).B)
              dut.io(l).in.bits.endGroup.poke((f==k-1).B)
              dut.io(l).in.bits.last.poke((sent(l)==assigned(l)*k-1).B)
              dut.io(l).out.ready.poke(((l!=0 || tick>150) && (tick+3*l)%7>=2).B)
              held(l)=valid && !dut.io(l).in.ready.peek().litToBoolean
              if(valid && !held(l)) sent(l)+=1
              if(dut.io(l).out.valid.peek().litToBoolean) {
                dut.io(l).out.bits.data(0).expect(expected(l+received(l)*p).S)
                dut.io(l).out.bits.last.expect((received(l)==assigned(l)-1).B)
                if(dut.io(l).out.ready.peek().litToBoolean) received(l)+=1
              }
            }
            if(tick==150) assert(received(0)==0 && received.drop(1).sum==assigned.drop(1).sum)
            dut.clock.step(); tick+=1
          }
          assert(received.toVector==assigned && sent.toVector==assigned.map(_*k))
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
        }
      }
    }
  }

  for (p <- Seq(1,2,4,8); (k,n) <- Seq((1,1),(3,2),(5,4),(7,9))) {
    it should s"preserve exact reductions, bias wrapping, tails and repeated models K=$k N=$n P=$p" in {
      val m = fixture(k,n,tail=true)
      test(new ModelExecutor(m,p)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        for (run <- 0 until 2) {
          val input=values(k).map(_+run)
          sendTensor(dut.clock,dut.io.in,input)
          dut.clock.step(20)
          receiveTensor(dut.clock,dut.io.out,golden(m,input,true),10000,s"P=$p repeated Linear")
          dut.clock.step(3)
        }
      }
    }
  }

  for (p <- Seq(1,2,4,8)) {
    it should s"measure unchanged scalar work with neuron scaling at P=$p" in {
      val m=fixture(63,32,tail=true)
      test(Verification.withEnabled(true) { new LinearMetricsHarness(m,p) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        for (run <- 0 until 2) {
          val input=values(63); val expected=golden(m,input,true)
          var tick=0; var sent=0; var received=0; var start=0; var stage=0
          var reads=0L; var readStalls=0; var writeStalls=0; var conflicts=0
          val accepted=Array.fill(p)(0L); val results=Array.fill(p)(0L)
          while (received<expected.size && tick<20000) {
            dut.io.in.valid.poke((sent<input.size).B)
            dut.io.in.bits.last.poke((sent+p>=input.size).B)
            for (l <- 0 until p) {
              dut.io.in.bits.laneValid(l).poke((sent+l<input.size).B)
              dut.io.in.bits.data(l).poke(input.lift(sent+l).getOrElse(BigInt(0)).S)
            }
            dut.io.out.ready.poke(true.B)
            if (dut.io.status.stageStarted.peek().litToBoolean) start=tick
            if (dut.io.status.stageFinished.peek().litToBoolean) stage=tick-start
            if (tick>start && stage==0) {
              reads += dut.metrics.physicalReads.peek().litValue.toLong
              if(dut.metrics.readStall.peek().litToBoolean) readStalls+=1
              if(dut.metrics.writeStall.peek().litToBoolean) writeStalls+=1
              if(dut.metrics.readConflict.peek().litToBoolean) conflicts+=1
              for(l <- 0 until p) {
                if(dut.metrics.laneInput(l).peek().litToBoolean) accepted(l)+=1
                if(dut.metrics.laneOutput(l).peek().litToBoolean) results(l)+=1
              }
            }
            if (sent<input.size && dut.io.in.ready.peek().litToBoolean) sent+=p
            if (dut.io.out.valid.peek().litToBoolean) {
              for(l <- 0 until p) {
                val valid=received+l<expected.size
                dut.io.out.bits.laneValid(l).expect(valid.B)
                if(valid) dut.io.out.bits.data(l).expect(expected(received+l).S)
              }
              dut.io.out.bits.last.expect((received+p>=expected.size).B)
              received+=p
            }
            dut.clock.step(); tick+=1
          }
          assert(received>=expected.size && stage>0)
          if(p>1) { assert(accepted.sum==63*32); assert(results.sum==32); assert(reads < 63*32) }
          info(s"LINEAR-BENCH P=$p run=$run model=$tick stage=$stage reads=$reads inputs=${accepted.toVector} outputs=${results.toVector} read_stalls=$readStalls write_stalls=$writeStalls activation_conflicts=$conflicts parameter_conflicts=0")
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step(3)
        }
      }
    }
  }

  for(p <- Seq(2,4,8)) {
    it should s"retain separately stored requantization and element-wise stages P=$p" in {
      val m=fixture(7,9,tail=true)
      test(new ModelExecutor(m,p,chainOperators=false)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        for(_ <- 0 until 2) {
          val input=values(7)
          sendTensor(dut.clock,dut.io.in,input)
          receiveTensor(dut.clock,dut.io.out,golden(m,input,true),10000,s"Stored tail P=$p")
          dut.clock.step(3)
        }
      }
    }
  }

  for((p,n,tail) <- Seq((2,9,false),(4,9,false),(8,9,false),(16,10,false),(16,1,false),(32,65,true))) {
    it should s"align delayed responses and channel-spaced features under write stalls and reset P=$p N=$n tail=$tail" in {
      val m=fixture(15,n,tail=tail)
      val base=SchedulingPlan.build(m)
      val plan=base.stages.head.copy(inputStorage=StorageLayout.ChannelSpaced(5,8))
      val input=values(15); val expected=golden(m,input,tail)
      test(new BankedStageScheduler(m,plan,p,24 max base.capacity,32,NumericalPrecision.fromSystemProperties, readReservations = 8))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        case class Reply(data:Vector[BigInt], mask:Vector[Boolean], due:Int)
        dut.clock.setTimeout(0)
        dut.io.start.poke(false.B); dut.io.read.ready.poke(false.B)
        dut.io.response.valid.poke(false.B); dut.io.response.bits.tag.poke(0.U)
        for(l <- 0 until p) {
          dut.io.response.bits.data(l).poke(0.S); dut.io.response.bits.laneValid(l).poke(false.B)
        }
        dut.io.write.ready.poke(false.B); dut.clock.step()
        for(run <- 0 until 3) {
          dut.io.start.poke(true.B); dut.clock.step(); dut.io.start.poke(false.B)
          val replies=mutable.Queue.empty[Reply]; val seen=mutable.Set.empty[Int]
          var tick=0; var held=Option.empty[(Vector[BigInt],Vector[BigInt],Vector[Boolean],Boolean)]
          while(!dut.io.drained.peek().litToBoolean && tick<5000 && (run!=0 || tick<30)) {
            dut.io.read.ready.poke((tick%7!=1).B)
            val reply=replies.headOption.filter(_.due<=tick)
            dut.io.response.valid.poke(reply.nonEmpty.B)
            dut.io.response.bits.tag.poke(0.U)
            for(l <- 0 until p) {
              dut.io.response.bits.laneValid(l).poke(reply.exists(_.mask(l)).B)
              dut.io.response.bits.data(l).poke(reply.map(_.data(l)).getOrElse(BigInt(0)).S)
            }
            dut.io.write.ready.poke((tick>=200 && tick%13>=8).B)
            if(dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
              val mask=dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
              assert(mask.drop(n).forall(!_))
              val data=Vector.tabulate(p){ l =>
                if(mask(l)) {
                  val a=dut.io.read.bits.address(l).peek().litValue.toInt
                  assert(a%8<5 && a<21)
                  input(a/8*5+a%8)
                } else BigInt(0)
              }
              replies.enqueue(Reply(data,mask,tick+2+tick%9))
            }
            if(reply.nonEmpty && dut.io.response.ready.peek().litToBoolean) replies.dequeue()
            if(dut.io.write.valid.peek().litToBoolean) {
              val a=dut.io.write.bits.address.map(_.peek().litValue).toVector
              val d=dut.io.write.bits.data.map(_.peek().litValue).toVector
              val mask=dut.io.write.bits.enable.map(_.peek().litToBoolean).toVector
              val last=dut.io.write.bits.last.peek().litToBoolean
              held.foreach(v => assert(v==((a,d,mask,last))))
              if(dut.io.write.ready.peek().litToBoolean) {
                assert(last==(seen.size+mask.count(identity)==n))
                assert(mask.drop(n).forall(!_))
                for(l <- 0 until p if mask(l)) {
                  val o=a(l).toInt
                  assert(o % p == l, "Original logical lane ID must be preserved")
                  assert(!seen(o)); assert(d(l)==expected(o)); seen+=o
                }
                held=None
              } else held=Some((a,d,mask,last))
            } else assert(held.isEmpty)
            dut.clock.step(); tick+=1
          }
          if(run!=0) { assert(seen.toSet==expected.indices.toSet); assert(replies.isEmpty); dut.io.drained.expect(true.B) }
          dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.response.valid.poke(false.B)
        }
      }
    }
  }

  it should "elaborate only nonempty chains with partitioned parameter rows and exactly 2P activation banks" in {
    for(p <- Seq(2,4,8,16,32,64); n <- Seq(1,10,p,p+1,128).distinct) {
      val m=fixture(7,n,tail=false)
      val plan=SchedulingPlan.build(m)
      val rtl=(new ChiselStage).emitChirrtl(Verification.withEnabled(false){
        if(p<=8) new ModelExecutor(m,p)
        else new BankedStageScheduler(m,plan.stages.head,p,plan.capacity,plan.storageWidth,NumericalPrecision.fromSystemProperties, readReservations = 8)
      },
        Array("--target-dir",s"build/parallel-linear/structure/p${p}n$n"))
      def count(name:String)=rtl.linesIterator.map(_.trim.split("\\s+")).count(f =>
        f.length>=4 && f(0)=="inst" && f(2)=="of" && f(3).matches(name+"(?:_[0-9]+)?"))
      val active = p min n
      assert(count("Linear")==active && count("StageScheduler")==active && count("LaneTraversal")==active)
      assert(count("StoredLinear")==0 && count("ActivationBank")== (if(p<=8) 2*p else 0))
      val laneIds = "inst lane_([0-9]+) of StageScheduler".r.findAllMatchIn(rtl).map(_.group(1).toInt).toVector
      assert(laneIds == (0 until active))
      assert("inst results_[0-9]+ of Queue".r.findAllIn(rtl).size == active)
      assert(count("ParameterMemory")==2*(p min n))
      assert(count("ParameterMemoryBank")==2*(p min n))
      val depths="parameter DEPTH = ([0-9]+)".r.findAllMatchIn(rtl).map(_.group(1).toInt).sum
      assert(depths==n*8,s"Parameter capacity $depths != ${n*8}")
      assert(!rtl.contains("div(") && !rtl.contains("rem("))
    }
  }
}
