package generator

import chisel3._
import chisel3.util._
import chiseltest._
import config.Verification
import control.TraversalRequest
import interfaces._
import memory._
import org.scalatest.flatspec.AnyFlatSpec

/** A real fabric with a response hold to reach its reservation limit exactly. */
class BankedMetadataCapacityHarness(p: Int, slots: Int, dual: Boolean, pipelining: Boolean) extends Module {
  val banks = if (dual) p / 2 else p
  val capacity = p * banks + 1
  val fabric = Module(new BankedActivationMemory(capacity, p, 8, slots,
    dualPortActivation = dual, pipelining = pipelining))
  val dispatcher = Module(new BankedReadDispatcher(capacity, p, 8, readReservations = fabric.slots, depth = (2 * slots + 2) max 8))
  val io = IO(new Bundle {
    val configure = Input(Bool())
    val write = Flipped(new StreamPort(new BankedWriteRequest(capacity, p, 8)))
    val full = Output(Bool())
    val release = Input(Bool())
    val requests = Input(Vec(p, new TraversalRequest(1, capacity, 8)))
    val advance = Output(Vec(p, Bool()))
    val operands = Vec(p, new TraversalStreamPort(1, 8))
    val outstanding = Output(UInt(log2Ceil(slots + 1).W))
    val offered = Output(Bool())
    val accepted = Output(Bool())
    val retired = Output(Bool())
    val busy = Output(Bool())
  })
  fabric.io.restart := false.B
  fabric.io.configure.valid := io.configure
  fabric.io.configure.bits.load := true.B
  fabric.io.configure.bits.length := capacity.U
  fabric.io.write <> io.write
  io.full := fabric.io.sourceFull
  fabric.io.read <> dispatcher.io.read
  dispatcher.io.response.valid := fabric.io.response.valid && io.release
  dispatcher.io.response.bits := fabric.io.response.bits
  fabric.io.response.ready := dispatcher.io.response.ready && io.release
  dispatcher.io.requests := io.requests
  io.advance := dispatcher.io.advance
  io.operands <> dispatcher.io.operands
  io.offered := dispatcher.io.read.valid
  io.accepted := fabric.io.read.fire
  io.retired := fabric.io.response.fire
  val outstanding = RegInit(0.U(log2Ceil(slots + 1).W))
  when(io.accepted =/= io.retired) {
    outstanding := Mux(io.accepted, outstanding + 1.U, outstanding - 1.U)
  }
  assert(outstanding <= slots.U)
  io.outstanding := outstanding
  io.busy := dispatcher.io.busy || fabric.io.readBusy
}

class BankedMetadataCapacitySpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "fabric bounded dispatcher metadata"

  it should "derive strict power-of-two headroom independently of lane count" in {
    for ((reservations, depth) <- Seq((1, 2), (2, 4), (3, 4), (4, 8), (8, 16), (16, 32), (64, 128))) {
      assert(BankedReadDispatcher.metadataDepth(reservations) == depth)
      assert(depth > reservations && isPow2(depth))
    }
    for (invalid <- Seq(0, -1, 1 << 30, Int.MaxValue)) {
      intercept[IllegalArgumentException] { BankedReadDispatcher.metadataDepth(invalid) }
    }
  }

  it should "retain observable full-queue admission when the existing capacity is smaller than headroom" in {
    test(Verification.withEnabled(true) {
      new BankedReadDispatcher(17, 2, 8, readReservations = 4)
    }).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      assert(dut.metadataDepth == 4)
      dut.io.read.ready.poke(true.B)
      dut.io.response.valid.poke(false.B)
      dut.io.response.bits.tag.poke(0.U)
      for (l <- 0 until 2) {
        val r = dut.io.requests(l)
        r.address(0).poke(0.U); r.enable(0).poke(false.B); r.laneValid(0).poke(true.B)
        r.paddingValue.poke(0.S); r.first.poke(true.B); r.endGroup.poke(true.B); r.last.poke(false.B)
        dut.io.operands(l).ready.poke(false.B)
        dut.io.response.bits.laneValid(l).poke(true.B)
        dut.io.response.bits.data(l).poke(0.S)
      }
      // Four accepted reads fill metadata; two packed requests remain pending.
      for (_ <- 0 until 4) { dut.clock.step(); dut.io.read.valid.expect(true.B) }
      dut.clock.step()
      dut.io.read.valid.expect(false.B)
      dut.io.response.valid.poke(true.B)
      dut.io.response.ready.expect(true.B)
      dut.io.read.valid.expect(false.B) // preserve the original non-pipelined full behavior
      dut.clock.step()
      dut.io.response.valid.poke(false.B)
      dut.io.read.valid.expect(true.B)
    }
  }

  for ((p, slots, dual, pipeline) <- Seq((1, 1, false, false), (4, 4, false, false),
    (8, 8, true, true), (32, 4, true, true))) {
    it should s"fill all $slots reservations, retire/refill, drain and restart at P=$p dual=$dual pipeline=$pipeline" in {
      test(Verification.withEnabled(true) { new BankedMetadataCapacityHarness(p, slots, dual, pipeline) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          dut.clock.setTimeout(0)
          val banks = if (dual) p / 2 else p
          val capacity = p * banks + 1
          def initialize(): Unit = {
            dut.io.configure.poke(false.B); dut.io.write.valid.poke(false.B); dut.io.release.poke(false.B)
            for (l <- 0 until p) {
              dut.io.requests(l).laneValid(0).poke(false.B)
              dut.io.operands(l).ready.poke(false.B)
            }
            dut.reset.poke(true.B); dut.clock.step(2); dut.reset.poke(false.B)
            dut.io.busy.expect(false.B); dut.io.outstanding.expect(0.U)
            dut.io.configure.poke(true.B); dut.clock.step(); dut.io.configure.poke(false.B)
            for (base <- 0 until capacity by p) {
              dut.io.write.valid.poke(true.B)
              dut.io.write.bits.last.poke((base + p >= capacity).B)
              for (l <- 0 until p) {
                dut.io.write.bits.address(l).poke((base + l).U)
                dut.io.write.bits.enable(l).poke((base + l < capacity).B)
                dut.io.write.bits.data(l).poke(((base + l) % 101 - 50).S)
              }
              var wait = 0
              while (!dut.io.write.ready.peek().litToBoolean && wait < 1000) { dut.clock.step(); wait += 1 }
              assert(wait < 1000); dut.clock.step()
            }
            dut.io.write.valid.poke(false.B)
            var wait = 0
            while (!dut.io.full.peek().litToBoolean && wait < 1000) { dut.clock.step(); wait += 1 }
            assert(wait < 1000)
          }
          // Complete, cancel with a full fabric and packed requests, then complete
          // again. The reset models the executor's stage activation boundary.
          for (cancel <- Seq(false, true, false)) {
            initialize()
            val assigned = Array.fill(p)(0)
            val consumed = Array.fill(p)(0)
            var tick = 0; var peak = 0; var replacements = 0; var independent = false
            val registeredAdmission = dut.fabric.pipelinePlan.registerReadAdmission
            var refillDue = false
            var releaseAt = Int.MaxValue
            val held = Array.fill[Option[(BigInt, Boolean, Boolean, Boolean)]](p)(None)
            while ((if (cancel) peak < slots || tick < releaseAt else consumed.exists(_ < 30)) && tick < 4000) {
              val occupancy = dut.io.outstanding.peek().litValue.toInt
              peak = peak max occupancy
              if (peak == slots && releaseAt == Int.MaxValue) releaseAt = tick + 5
              dut.io.release.poke((!cancel && tick >= releaseAt).B)
              for (l <- 0 until p) {
                val n = assigned(l)
                val r = dut.io.requests(l)
                val address = if (n % 3 == 1) l * banks else 0
                r.address(0).poke(address.U)
                r.enable(0).poke((n % 3 != 0).B) // whole padding packets, conflicts, broadcasts
                r.laneValid(0).poke((n < 30).B)
                r.paddingValue.poke((-100 + l).S)
                r.first.poke((n % 4 == 0).B)
                r.endGroup.poke((n % 4 == 3 || n == 29).B)
                r.last.poke((n == 29).B)
                dut.io.operands(l).ready.poke((if (l == 0) tick >= 500 && tick % 7 != 1 else tick % 5 != 2).B)
              }
              val accepted = dut.io.accepted.peek().litToBoolean
              val retired = dut.io.retired.peek().litToBoolean
              val offered = dut.io.offered.peek().litToBoolean
              if (refillDue) {
                assert(occupancy == slots - 1 && accepted, s"Missing refill on returned credit at tick $tick")
                replacements += 1
              }
              if (occupancy == slots && retired && replacements == 0) {
                assert(offered, s"Dispatcher withheld pending request at first full retirement on tick $tick")
                info(s"FULL P=$p tick=$tick occupancy=$occupancy offered=$offered retired=$retired accepted=$accepted")
              }
              refillDue = registeredAdmission && occupancy == slots && retired && offered
              if (occupancy == slots && retired && offered) {
                assert(accepted == !registeredAdmission, s"Unexpected full-retirement admission at tick $tick")
                if (accepted) replacements += 1
              }
              for (l <- 0 until p) {
                if (dut.io.advance(l).peek().litToBoolean) assigned(l) += 1
                val out = dut.io.operands(l)
                if (out.valid.peek().litToBoolean) {
                  val n = consumed(l)
                  val address = if (n % 3 == 1) l * banks else 0
                  out.bits.data(0).expect((if (n % 3 == 0) -100 + l else address % 101 - 50).S)
                  out.bits.first.expect((n % 4 == 0).B)
                  out.bits.endGroup.expect((n % 4 == 3 || n == 29).B)
                  out.bits.last.expect((n == 29).B)
                  out.bits.laneValid(0).expect(true.B)
                  val payload = (out.bits.data(0).peek().litValue, out.bits.first.peek().litToBoolean,
                    out.bits.endGroup.peek().litToBoolean, out.bits.last.peek().litToBoolean)
                  held(l).foreach(previous => assert(previous == payload, "Stalled lane payload changed"))
                  if (out.ready.peek().litToBoolean) { consumed(l) += 1; held(l) = None }
                  else held(l) = Some(payload)
                } else assert(held(l).isEmpty, "Stalled lane lost valid")
              }
              if (p > 1 && tick < 500 && consumed(0) == 0 && consumed(1) > 8) independent = true
              dut.clock.step(); tick += 1
            }
            assert(tick < 4000 && peak == slots)
            if (cancel) { dut.io.busy.expect(true.B); assert(consumed.forall(_ == 0)) }
            else {
              assert(consumed.forall(_ == 30) && assigned.forall(_ == 30))
              assert(replacements > 0)
              if (p > 1) assert(independent)
              dut.io.busy.expect(false.B); dut.io.outstanding.expect(0.U)
            }
            info(s"METADATA P=$p slots=$slots cancel=$cancel peak=$peak full_replacements=$replacements clocks=$tick")
          }
        }
    }
  }
}
