package model

import chisel3._
import chisel3.stage.ChiselStage
import chiseltest._
import config.{NumericalPrecision, Verification}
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
  val delivery = Module(new ConvParameterDelivery(p, lanes, weights, biases))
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

class ParallelConvSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "buffered output-channel scalar Conv execution"
  private val q = QuantizedTensorSpec("input", "int8", 8, true, 1.0, 0)
  private def values(n: Int): Vector[BigInt] = Vector.tabulate(n)(i => BigInt((i * 29 + 7) % 256 - 128))
  private val shapes = Seq(
    Window(2,3,5,7,3,1,1), // overlapping odd planes; row/channel crossings and partial P=4
    Window(3,3,5,7,2,2,0), // stride and channel-spaced destinations
    Window(2,5,3,3,3,1,0), // output strides cross several channels
    Window(1,2,1,1,1,1,0), // empty assignments, singleton ROMs/reductions
    Window(2,3,1,2,1,2,3), // entirely padded windows; no physical activation reads
    Window(2,6,7,9,2,3,1), // skipped rows and a partial channel group
    Window(2,3,2,3,5,2,3)) // kernel larger than input; multiple padded cache rows
  private def fixture(p: Window, tail: Boolean): QuantizedModel = {
    val dir = Paths.get(s"build/parallel-conv/fixtures/${p.inChannels}-${p.outChannels}-${p.height}-${p.width}-${p.kernelSize}-${p.stride}-${p.padding}")
    Files.createDirectories(dir)
    // Some channels intentionally share weights, but retain distinct biases.
    val w = Vector.tabulate(p.outChannels*p.taps)(i => values(p.taps*2)(i % (p.taps*2)))
    val b = Vector.tabulate(p.outChannels)(i => if(i%3==0) BigInt(Int.MaxValue) else if(i%3==1) BigInt(Int.MinValue) else BigInt(31-i*7))
    def parameter(name: String, v: Vector[BigInt], shape: Seq[Int], bits: Int): ParameterData = {
      val file = dir.resolve(name+".hex"); val mask = (BigInt(1)<<bits)-1
      Files.write(file,v.map(x => (x & mask).toString(16)).mkString("","\n","\n").getBytes("UTF-8"))
      ParameterData(name,file,shape,bits,true,1.0,0,v)
    }
    val weights=parameter("weight",w,Seq(p.outChannels,p.inChannels,p.kernelSize,p.kernelSize),8)
    val biases=parameter("bias",b,Seq(p.outChannels),32)
    def spec(d:ParameterData)=ParameterSpec(d.name,d.file.toString,d.shape,d.values.size,s"int${d.bits}",d.bits,true,1.0,0)
    val shape=Seq(p.outChannels,p.outputHeight,p.outputWidth)
    val conv=ConvNode("conv",q,spec(weights),spec(biases),AccumulatorSpec("int32",32,true,1.0),"sum",shape,
      ConvAttributes(Seq(1,1),1,Seq(p.kernelSize,p.kernelSize),Seq.fill(4)(p.padding),Seq.fill(2)(p.stride)))
    val nodes=if(tail) Seq(conv,ReLUNode("relu","sum","positive"),
      RequantizeNode("round","positive",q.copy(tensor="output",zeroPoint = -3),RequantizationParams(1.0/65536))) else Seq(conv)
    new QuantizedModel("conv_fixture","test",ParameterFormat("twos_complement",1),
      Seq(ModelPort("input",Seq(1,p.inChannels,p.height,p.width),"int8",None)),
      Seq(ModelPort(nodes.last.outputTensor,1+:shape,if(tail) "int8" else "int32",Some(nodes.last.outputTensor))),
      nodes,Map("input"->QuantizationParams(1.0,0,"int8")),Map("weight"->weights,"bias"->biases))
  }
  private def taps(p: Window, input: Seq[BigInt], o: Int): Vector[BigInt] = {
    val oy=o/p.outputWidth%p.outputHeight; val ox=o%p.outputWidth
    (for(ic <- 0 until p.inChannels; ky <- 0 until p.kernelSize; kx <- 0 until p.kernelSize) yield {
      val y=oy*p.stride+ky-p.padding; val x=ox*p.stride+kx-p.padding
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

  for(lanes <- Seq(1,2,4,8); (p,i) <- shapes.zipWithIndex) {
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

  for(lanes <- Seq(2,4,8); pad <- Seq(0,1)) {
    it should s"align delayed spaced activation responses, held writes and reset cancellation P=$lanes pad=$pad" in {
      val p=Window(3,5,3,5,2,1,pad); val m=fixture(p,false)
      val plan=ExecutionPlan.build(m).stages.head.copy(inputStorage=StorageLayout.ChannelSpaced(15,21))
      val input=values(p.elements); val expected=golden(m,p,input,false)
      val capacity=plan.output.elements max 80
      test(new BankedExecutionStage(m,plan,lanes,capacity,32,NumericalPrecision.fromSystemProperties))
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
                for(l <- 0 until lanes if mask(l)) {
                  val physical=a(l).toInt
                  val o=plan.outputStorage match {
                    case StorageLayout.Packed => physical
                    case StorageLayout.ChannelSpaced(block,stride) =>
                      assert(physical%stride<block)
                      physical/stride*block+physical%stride
                  }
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

  for(lanes <- Seq(2,4,8)) {
    it should s"stream cached 28x28 windows without bubbles and prefetch rows safely P=$lanes" in {
      val p = Window(1,lanes,28,28,3,1,0)
      val input = values(p.elements)
      val expected = (0 until p.outputHeight*p.outputWidth).flatMap(o => taps(p,input,o)).toVector
      test(new control.BufferedConvControl(p,lanes,p.elements,8,StorageLayout.Packed,8))
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        case class Reply(data: Vector[BigInt], mask: Vector[Boolean], due: Int)
        dut.clock.setTimeout(0)
        dut.io.start.poke(false.B); dut.io.advance.poke(false.B)
        dut.io.read.ready.poke(false.B); dut.io.response.valid.poke(false.B)
        dut.io.response.bits.tag.poke(0.U)
        for(l <- 0 until lanes) {
          dut.io.response.bits.data(l).poke(0.S)
          dut.io.response.bits.laneValid(l).poke(false.B)
        }
        dut.clock.step()
        // Cancel with operands in flight, then run both an uninterrupted and a
        // delayed/backpressured traversal. No reset may clear the RAM contents.
        for(run <- 0 until 3) {
          val stress = run == 2
          val replies = mutable.Queue.empty[Reply]
          val addresses = mutable.Set.empty[Int]
          var held = Option.empty[(BigInt,BigInt,BigInt,BigInt)]
          var tick = 0; var received = 0; var previous = -1; var overlapped = false
          dut.io.start.poke(true.B); dut.clock.step(); dut.io.start.poke(false.B)
          while(!dut.io.drained.peek().litToBoolean && tick < 30000 && (run != 0 || received < 7)) {
            dut.io.read.ready.poke((!stress || tick%7 != 1).B)
            dut.io.advance.poke((!stress || tick%23 >= 11).B)
            val reply = replies.headOption.filter(_.due <= tick)
            dut.io.response.valid.poke(reply.nonEmpty.B)
            for(l <- 0 until lanes) {
              dut.io.response.bits.data(l).poke(reply.map(_.data(l)).getOrElse(BigInt(0)).S)
              dut.io.response.bits.laneValid(l).poke(reply.exists(_.mask(l)).B)
            }
            if(dut.io.read.valid.peek().litToBoolean && dut.io.read.ready.peek().litToBoolean) {
              val mask = dut.io.read.bits.laneValid.map(_.peek().litToBoolean).toVector
              val data = Vector.tabulate(lanes) { l =>
                if(mask(l)) {
                  dut.io.read.bits.enable(l).expect(true.B)
                  val a = dut.io.read.bits.address(l).peek().litValue.toInt
                  assert(a < input.size && !addresses(a), s"Invalid or repeated row-refill address $a")
                  addresses += a; input(a)
                } else BigInt(0)
              }
              replies.enqueue(Reply(data,mask,tick+2+(if(stress) tick%9 else 0)))
              overlapped ||= dut.io.valid.peek().litToBoolean
            }
            if(reply.nonEmpty && dut.io.response.ready.peek().litToBoolean) replies.dequeue()
            if(dut.io.valid.peek().litToBoolean) {
              val value = (dut.io.operand.peek().litValue,dut.io.tap.peek().litValue,
                dut.io.group.peek().litValue,dut.io.position.peek().litValue)
              held.foreach(v => assert(v == value, "A stalled tap and its metadata must remain stable"))
              assert(received < expected.size)
              assert(value == ((expected(received),BigInt(received%p.taps),BigInt(0),BigInt(received/p.taps))))
              if(dut.io.advance.peek().litToBoolean) {
                if(run == 1 && previous >= 0) assert(tick == previous+1, s"Unnecessary tap bubble at $received")
                previous = tick; received += 1; held = None
              } else held = Some(value)
            } else assert(held.isEmpty)
            dut.clock.step(); tick += 1
          }
          if(run != 0) {
            assert(received == expected.size && replies.isEmpty && held.isEmpty)
            assert(addresses.size == p.elements && overlapped)
            dut.io.drained.expect(true.B)
            info(s"CONV-STREAM P=$lanes stress=$stress taps=$received cycles=$tick row_reads=${addresses.size}")
          } else assert(received == 7 && !dut.io.drained.peek().litToBoolean)
          dut.reset.poke(true.B)
          dut.io.valid.expect(false.B); dut.io.read.valid.expect(false.B); dut.io.response.ready.expect(false.B)
          dut.clock.step(2); dut.reset.poke(false.B)
          dut.io.response.valid.poke(false.B)
        }
      }
    }
  }

  for(lanes <- Seq(2,4,8)) {
    it should s"run every MAC continuously through real activation memory for 28x28 Conv P=$lanes" in {
      val p = Window(1,lanes,28,28,3,1,0)
      val m = fixture(p,tail=true)
      val input = values(p.elements)
      val expected = golden(m,p,input,true)
      val tapsPerLane = p.outputHeight*p.outputWidth*p.taps
      test(Verification.withEnabled(true) { new LinearMetricsHarness(m,lanes) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        dut.clock.setTimeout(0)
        dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step()
        // Includes real bank arbitration, parameter ROMs, lane pipelines, result
        // queues and physical output commits, rather than an always-ready tap sink.
        for(run <- 0 until 2) {
          var sent = 0; var received = 0; var tick = 0
          var previousTap = -1; var previousResult = -1
          var tapCount = 0; var resultCount = 0; var reads = 0; var writes = 0
          var executing = false
          while(received < expected.size && tick < 30000) {
            dut.io.in.valid.poke((sent < input.size).B)
            dut.io.in.bits.last.poke((sent+lanes >= input.size).B)
            for(l <- 0 until lanes) {
              dut.io.in.bits.laneValid(l).poke((sent+l < input.size).B)
              dut.io.in.bits.data(l).poke(input.lift(sent+l).getOrElse(BigInt(0)).S)
            }
            dut.io.out.ready.poke(true.B)
            if(dut.io.status.stageStarted.peek().litToBoolean) executing = true
            if(executing) {
              reads += dut.metrics.physicalReads.peek().litValue.toInt
              writes += dut.metrics.physicalWrites.peek().litValue.toInt
              dut.metrics.writeStall.expect(false.B)
              dut.metrics.resultWait.expect(0.U)
              val inputs = dut.metrics.laneInput.map(_.peek().litToBoolean)
              if(inputs.exists(identity)) {
                assert(inputs.forall(identity), "All output-channel lanes must accept the same tap")
                if(previousTap >= 0) assert(tick == previousTap+1, s"MAC input bubble after tap $tapCount")
                previousTap = tick; tapCount += 1
              }
              val outputs = dut.metrics.laneOutput.map(_.peek().litToBoolean)
              if(outputs.exists(identity)) {
                assert(outputs.forall(identity))
                if(previousResult >= 0) assert(tick == previousResult+p.taps, "A result must finish every nine taps")
                previousResult = tick; resultCount += 1
              }
            }
            if(dut.io.status.stageFinished.peek().litToBoolean) executing = false
            if(sent < input.size && dut.io.in.ready.peek().litToBoolean) sent += lanes
            if(dut.io.out.valid.peek().litToBoolean) {
              for(l <- 0 until lanes) {
                val enabled = received+l < expected.size
                dut.io.out.bits.laneValid(l).expect(enabled.B)
                if(enabled) dut.io.out.bits.data(l).expect(expected(received+l).S)
              }
              dut.io.out.bits.last.expect((received+lanes >= expected.size).B)
              received += lanes
            }
            dut.clock.step(); tick += 1
          }
          assert(received >= expected.size && tapCount == tapsPerLane)
          assert(resultCount == p.outputHeight*p.outputWidth)
          assert(reads == input.size && writes == expected.size)
          info(s"CONV-CONTINUOUS P=$lanes run=$run consecutive_taps=$tapCount results_per_lane=$resultCount reads=$reads writes=$writes cycles=$tick")
          dut.io.in.valid.poke(false.B); dut.io.out.ready.poke(false.B); dut.clock.step(3)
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

  it should "elaborate P scalar cores and unique parameter capacity with scalar and dual-port activation banks" in {
    for(p <- Seq(2,4,8); channels <- Seq(1,3,9); dual <- Seq(false,true)) {
      val w=Window(2,channels,3,5,2,1,0); val m=fixture(w,false)
      val rtl=(new ChiselStage).emitChirrtl(Verification.withEnabled(false){new BankedModelExecutor(m,p,NumericalPrecision.fromSystemProperties,dualPortActivation=dual)},
        Array("--target-dir",s"build/parallel-conv/structure/p${p}c${channels}dual$dual"))
      def count(name:String)=rtl.linesIterator.map(_.trim.split("\\s+")).count(f =>
        f.length>=4 && f(0)=="inst" && f(2)=="of" && f(3).matches(name+"(?:_[0-9]+)?"))
      assert(count("Conv")==p && count("StoredConv")==0)
      assert(count("ActivationBank")== (if(dual) 0 else 2*p))
      assert(count("DualPortRAM")== (if(dual) p else 0))
      assert(count("ParameterMemory")==2*(p min channels))
      assert(count("ParameterMemoryBank")==2*(p min channels))
      val depths=rtl.split("\n\n").filter(_.contains("defname = ParameterMemoryBank"))
        .flatMap(block => "parameter DEPTH = ([0-9]+)".r.findAllMatchIn(block).map(_.group(1).toInt)).sum
      assert(depths==channels*(w.taps+1)); assert(!rtl.contains("div(") && !rtl.contains("rem("))
    }
  }
}
