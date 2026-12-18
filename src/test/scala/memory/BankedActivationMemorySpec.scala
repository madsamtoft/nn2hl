package memory

import chisel3._
import chisel3.stage.ChiselStage
import chisel3.util._
import chiseltest._
import config.Verification
import org.scalatest.flatspec.AnyFlatSpec
import scala.util.Random

// Preserve the rejected prefix experiment for exhaustive equivalence checks.
// This helper is test-only; production retains its original two-encoder selector.
private[memory] object ExperimentalCircularReadPriority {
  def apply(candidates: UInt, head: UInt, slots: Int): UInt = {
    if (slots == 4) {
      // Share parallel prefixes of all candidates and candidates at/after the
      // head. Before wrapping, only the latter prefix blocks a slot. After
      // wrapping, every lower slot and every remaining at/after-head slot does.
      val atOrAfter = (0 until slots).map(s => head <= s.U)
      val afterHead = (0 until slots).map(s => candidates(s) && atOrAfter(s))
      def any(xs: Seq[Bool]): Bool = xs.foldLeft(false.B)(_ || _)
      VecInit((0 until slots).map { s =>
        val lower = any((0 until s).map(candidates(_)))
        val lowerAfterHead = any(afterHead.take(s))
        val higherAfterHead = any(afterHead.drop(s + 1))
        candidates(s) && !lowerAfterHead && (atOrAfter(s) || !(lower || higherAfterHead))
      }).asUInt
    } else {
      val afterHead = VecInit((0 until slots).map(s => candidates(s) && s.U >= head)).asUInt
      Mux(afterHead.orR, PriorityEncoderOH(afterHead), PriorityEncoderOH(candidates))
    }
  }
}

class ObservedBankedMemory(capacity: Int, lanes: Int, slots: Int, val dual: Boolean = false,
                           pipeline: Boolean = config.MemoryPipelining.enabled)
  extends BankedActivationMemory(capacity, lanes, 16, slots, dualPortActivation = dual, pipelining = pipeline) {
  val probe = IO(Output(new Bundle {
    val read = Vec(2 * lanes, Bool())
    val readRow = Vec(2 * lanes, UInt(math.max(1, log2Ceil(capacity)).W))
    val write = Vec(2 * lanes, Bool())
    val writeRow = Vec(2 * lanes, UInt(math.max(1, log2Ceil(capacity)).W))
    val writeData = Vec(2 * lanes, SInt(16.W))
  }))
  for (buffer <- 0 until 2; bank <- 0 until lanes) {
    val index = buffer * lanes + bank
    if (dual) {
      val ram = dualBanks(buffer)(bank / 2).io
      val enabled = if (bank % 2 == 0) ram.en_a else ram.en_b
      val writing = if (bank % 2 == 0) ram.wren_a else ram.wren_b
      probe.read(index) := enabled && !writing
      probe.write(index) := enabled && writing
      probe.readRow(index) := (if (bank % 2 == 0) ram.addr_a else ram.addr_b)
      probe.writeRow(index) := probe.readRow(index)
      probe.writeData(index) := (if (bank % 2 == 0) ram.data_a else ram.data_b)
    } else {
      probe.read(index) := banks(buffer)(bank).io.readEnable
      probe.readRow(index) := banks(buffer)(bank).io.readRow
      probe.write(index) := banks(buffer)(bank).io.writeEnable
      probe.writeRow(index) := banks(buffer)(bank).io.writeRow
      probe.writeData(index) := banks(buffer)(bank).io.writeData
    }
  }
}

class ScalarBankedHarness(capacity: Int) extends Module {
  val fabric = Module(new BankedActivationMemory(capacity, 1, 16, 2))
  val adapter = Module(new BankedScalarReadAdapter(capacity, 16))
  val io = IO(new Bundle {
    val configure = Flipped(new interfaces.StreamPort(new Bundle {
      val load = Bool()
      val length = UInt(math.max(1, log2Ceil(capacity + 1)).W)
    }))
    val write = Flipped(new interfaces.StreamPort(new BankedWriteRequest(capacity, 1, 16)))
    val scalar = Flipped(new interfaces.TensorReadPort(1, capacity, 16))
    val completed = Output(Bool())
    val release = Output(Bool())
  })
  // Parent-facing ports above are wired explicitly to avoid inheriting a second
  // flip from a child-facing stream's direction.
  fabric.io.restart := false.B
  fabric.io.configure.valid := io.configure.valid
  fabric.io.configure.bits := io.configure.bits
  io.configure.ready := fabric.io.configure.ready
  fabric.io.write.valid := io.write.valid
  fabric.io.write.bits := io.write.bits
  io.write.ready := fabric.io.write.ready
  adapter.io.scalar <> io.scalar
  fabric.io.read <> adapter.io.request
  adapter.io.response <> fabric.io.response
  io.completed := fabric.io.completed
  io.release := adapter.io.release
}

// Constructor parameters select registration only; test bodies and seeds are shared.
abstract class BankedActivationMemoryBehaviors(
    accepts: (Int, Boolean) => Boolean, contracts: Boolean = false)
  extends AnyFlatSpec with ChiselScalatestTester {
  override def withFixture(test: NoArgTest): org.scalatest.Outcome =
    testutil.CiSimulationArtifacts.withFixture(test.name) { super.withFixture(test) }

  behavior of "partitioned ping-pong activation fabric"

  // Keep the original two-encoder network independent of the production helper.
  if (contracts) it should "match experimental circular priority and masked payloads exhaustively" in {
    for (depth <- Seq(1, 2, 4, 8)) {
      test(new Module {
        val io = IO(new Bundle {
          val eligible = Input(UInt(depth.W))
          val head = Input(UInt(math.max(1, log2Ceil(depth)).W))
          val selected = Output(UInt(depth.W))
          val original = Output(UInt(depth.W))
          val address = Output(UInt(8.W))
          val originalAddress = Output(UInt(8.W))
          val slot = Output(UInt(math.max(1, log2Ceil(depth)).W))
        })
        val afterHead = VecInit((0 until depth).map(s => io.eligible(s) && s.U >= io.head)).asUInt
        io.original := Mux(afterHead.orR, PriorityEncoderOH(afterHead), PriorityEncoderOH(io.eligible))
        io.selected := ExperimentalCircularReadPriority(io.eligible, io.head, depth)
        val addresses = (0 until depth).map(s => (17 + s * 29).U(8.W))
        io.address := Mux1H((0 until depth).map(s => io.selected(s) -> addresses(s)))
        io.originalAddress := Mux1H((0 until depth).map(s => io.original(s) -> addresses(s)))
        io.slot := OHToUInt(io.selected).pad(math.max(1, log2Ceil(depth)))
      }) { dut =>
        for (head <- 0 until depth; mask <- 0 until (1 << depth)) {
          dut.io.head.poke(head.U); dut.io.eligible.poke(mask.U)
          val winner = ((head until depth) ++ (0 until head)).find(s => (mask & (1 << s)) != 0)
          val expected = winner.map(1 << _).getOrElse(0)
          dut.io.original.expect(expected.U)
          dut.io.selected.expect(expected.U)
          dut.io.address.expect((if (depth == 1) 17 else winner.map(s => 17 + s * 29).getOrElse(0)).U)
          dut.io.originalAddress.expect(dut.io.address.peek())
          dut.io.slot.expect(winner.getOrElse(0).U)
        }
      }
    }
  }

  private case class Read(address: Vector[Int], active: Vector[Boolean], enabled: Vector[Boolean],
                          padding: Vector[Int], tag: Int) {
    def physicalReads: Int = address.indices.filter(i => active(i) && enabled(i)).map(address).distinct.size
  }

  private class Driver(val dut: ObservedBankedMemory, val capacity: Int, val lanes: Int) {
    var cycle = 0
    var readOps = Vector.empty[(Int, Int)]
    var readCycles = Vector.empty[(Int, Int)]
    var writeOps = Vector.empty[(Int, Int, Int)]
    var writeCycles = Vector.empty[String]
    private var queuedWrites = Vector.empty[Vector[(Int, Int, Int)]]
    def step(): Unit = {
      val reset = dut.reset.peek().litValue != 0 || dut.io.restart.peek().litToBoolean
      val oldCommitted = dut.io.committed.peek().litValue
      val configure = dut.io.configure.valid.peek().litToBoolean && dut.io.configure.ready.peek().litToBoolean
      var commits = 0
      var committedLanes = Set.empty[Int]
      if (reset) queuedWrites = Vector.empty
      for (i <- 0 until 2 * lanes) {
        if (dut.probe.read(i).peek().litToBoolean) {
          val address = dut.probe.readRow(i).peek().litValue.toInt * dut.bankCount +
            (if (dut.dual) (i % lanes) / 2 else i % lanes)
          assert(address < capacity && !reset)
          readOps :+= (i / lanes, address)
          readCycles :+= (cycle, address)
        }
        if (dut.probe.write(i).peek().litToBoolean) {
          val address = dut.probe.writeRow(i).peek().litValue.toInt * dut.bankCount +
            (if (dut.dual) (i % lanes) / 2 else i % lanes)
          assert(address < capacity && !reset)
          assert(queuedWrites.nonEmpty, "Physical write without an accepted packet")
          val port = i % lanes
          val eligible = queuedWrites.head.filter { case (lane, a, _) =>
            a % dut.bankCount == (if (dut.dual) port / 2 else port) &&
              (!dut.dual || lane / dut.bankCount == port % 2)
          }
          assert(eligible.nonEmpty, "Physical write changed head packet or port")
          val (lane, expectedAddress, expectedData) = eligible.minBy(_._1)
          assert(address == expectedAddress, "Physical write changed lane priority/address")
          dut.probe.writeData(i).expect(expectedData.S)
          assert(!committedLanes(lane), "Logical write committed on multiple ports")
          committedLanes += lane
          writeOps :+= ((i / lanes, address, dut.probe.writeData(i).peek().litValue.toInt))
          writeCycles :+= s"$cycle:${i / lanes}:$address:${dut.probe.writeData(i).peek().litValue}"
          commits += 1
        }
      }
      if (committedLanes.nonEmpty) {
        val left = queuedWrites.head.filterNot(v => committedLanes(v._1))
        queuedWrites = if (left.isEmpty) queuedWrites.tail else left +: queuedWrites.tail
      }
      if (!reset && dut.io.write.valid.peek().litToBoolean && dut.io.write.ready.peek().litToBoolean) {
        queuedWrites :+= (0 until lanes).filter(l => dut.io.write.bits.enable(l).peek().litToBoolean)
          .map(l => (l, dut.io.write.bits.address(l).peek().litValue.toInt,
            dut.io.write.bits.data(l).peek().litValue.toInt)).toVector
      }
      val oldSource = dut.io.sourceIsB.peek().litToBoolean
      dut.clock.step()
      if (!reset && !configure) dut.io.committed.expect((oldCommitted + commits).U)
      if (!reset && oldSource != dut.io.sourceIsB.peek().litToBoolean) dut.io.completed.expect(true.B)
      cycle += 1
    }
    def initialize(): Unit = {
      dut.io.restart.poke(false.B)
      dut.io.configure.valid.poke(false.B)
      dut.io.configure.bits.load.poke(true.B)
      dut.io.configure.bits.length.poke(1.U)
      dut.io.write.valid.poke(false.B)
      dut.io.write.bits.last.poke(false.B)
      dut.io.read.valid.poke(false.B)
      dut.io.response.ready.poke(false.B)
      for (l <- 0 until lanes) {
        dut.io.write.bits.enable(l).poke(false.B)
        dut.io.write.bits.address(l).poke(0.U)
        dut.io.write.bits.data(l).poke(0.S)
      }
      present(Read(Vector.fill(lanes)(0), Vector.fill(lanes)(false), Vector.fill(lanes)(false), Vector.fill(lanes)(0), 0))
      step()
    }
    def configure(length: Int, load: Boolean): Unit = {
      dut.io.configure.bits.length.poke(length.U)
      dut.io.configure.bits.load.poke(load.B)
      dut.io.configure.valid.poke(true.B)
      dut.io.configure.ready.expect(true.B)
      step()
      dut.io.configure.valid.poke(false.B)
      dut.io.enqueued.expect(0.U)
      dut.io.committed.expect(0.U)
    }
    def present(read: Read): Unit = {
      dut.io.read.bits.tag.poke(read.tag.U)
      for (l <- 0 until lanes) {
        dut.io.read.bits.address(l).poke(read.address(l).U)
        dut.io.read.bits.laneValid(l).poke(read.active(l).B)
        dut.io.read.bits.enable(l).poke(read.enabled(l).B)
        dut.io.read.bits.padding(l).poke(read.padding(l).S)
      }
    }
    def presentWrite(values: Seq[(Int, Int)], last: Boolean, rotation: Int = 0): Unit = {
      for (l <- 0 until lanes) {
        val element = (l - rotation + lanes) % lanes
        dut.io.write.bits.enable(l).poke((element < values.size).B)
        dut.io.write.bits.address(l).poke(values.lift(element).map(_._1).getOrElse(capacity).U)
        dut.io.write.bits.data(l).poke(values.lift(element).map(_._2).getOrElse(-777).S)
      }
      dut.io.write.bits.last.poke(last.B)
    }
    def fill(values: Seq[(Int, Int)], load: Boolean, bubbles: Boolean = false): Unit = {
      configure(values.size, load)
      val packets = values.grouped(lanes).toVector
      val startWrites = writeOps.size
      var sent = 0
      var ticks = 0
      var held = false
      var stalls = 0
      while (sent < packets.size && ticks < 5000) {
        val valid = held || !bubbles || ticks % 13 != 12
        presentWrite(packets(sent), sent == packets.size - 1, rotation = sent % lanes)
        dut.io.write.valid.poke(valid.B)
        val ready = dut.io.write.ready.peek().litToBoolean
        held = valid && !ready
        if (held) stalls += 1
        if (valid && ready) sent += 1
        step()
        ticks += 1
      }
      assert(sent == packets.size)
      dut.io.write.valid.poke(false.B)
      dut.io.enqueued.expect(values.size.U)
      while (!dut.io.completed.peek().litToBoolean && ticks < 6000) { step(); ticks += 1 }
      dut.io.completed.expect(true.B)
      dut.io.committed.expect(values.size.U)
      dut.io.writeActive.expect(false.B)
      val actual = writeOps.drop(startWrites)
      assert(actual.size == values.size)
      assert(actual.map { case (_, a, d) => a -> d }.toMap == values.toMap)
      assert(actual.map(_._1).distinct == Seq(if (load) 0 else if (dut.io.sourceIsB.peek().litToBoolean) 1 else 0))
      info(s"WRITE P=$lanes values=${values.size} cycles=$ticks input_stalls=$stalls")
      info(s"WRITETRACE P=$lanes values=${values.size} sha256=${traceFingerprint(writeCycles.drop(startWrites).mkString("|"))}")
      step()
      dut.io.completed.expect(false.B)
    }
    def reads(requests: Vector[Read], values: Map[Int, Int], stall: Boolean): Unit = {
      val startReads = readOps.size
      var sent = 0
      var received = 0
      var ticks = 0
      var held = false
      var saturated = false
      var heldOutput = false
      var responses = Vector.empty[String]
      val release = if (stall) dut.slots * lanes + 12 else 0
      val bound = release + (requests.size + dut.slots) * (lanes + 8)
      while (received < requests.size && ticks < bound) {
        val valid = sent < requests.size && (held || !stall || ticks % 5 != 1)
        if (sent < requests.size) present(requests(sent))
        dut.io.read.valid.poke(valid.B)
        val ready = ticks >= release && (!stall || ticks % 7 >= 2)
        dut.io.response.ready.poke(ready.B)
        val accepted = valid && dut.io.read.ready.peek().litToBoolean
        if (dut.io.response.valid.peek().litToBoolean) {
          assert(received < sent, "Response without accepted request")
          val r = requests(received)
          dut.io.response.bits.tag.expect(r.tag.U)
          for (l <- 0 until lanes) {
            dut.io.response.bits.laneValid(l).expect(r.active(l).B)
            val expected = if (!r.active(l)) 0 else if (!r.enabled(l)) r.padding(l) else values(r.address(l))
            dut.io.response.bits.data(l).expect(expected.S)
          }
          if (ready) {
            responses :+= s"$cycle:${r.tag}:${dut.io.response.bits.data.map(_.peek().litValue).mkString(",")}"
            received += 1
          } else heldOutput = true
        }
        held = valid && !dut.io.read.ready.peek().litToBoolean
        if (ticks < release && sent == dut.slots && held) saturated = true
        if (accepted) sent += 1
        step()
        ticks += 1
      }
      assert(sent == requests.size && received == requests.size, "Read progress bound exceeded")
      val expectedReads = requests.map { r =>
        if (dut.dual) r.active.indices.filter(l => r.active(l) && r.enabled(l))
          .map(l => (l / dut.bankCount, r.address(l))).distinct.size
        else r.physicalReads
      }.sum
      assert(readOps.size - startReads == expectedReads, "Read repeated or broadcast lost")
      if (stall && requests.size > dut.slots) assert(saturated && heldOutput)
      dut.io.read.valid.poke(false.B)
      dut.io.response.ready.poke(true.B)
      dut.io.readBusy.expect(false.B)
      for (_ <- 0 until 3) { dut.io.response.valid.expect(false.B); step() }
      info(s"READ P=$lanes transactions=$received cycles=$ticks physical_reads=${readOps.size - startReads}")
      val trace = readCycles.drop(startReads).map { case (clock, address) => s"$clock:$address" }.mkString("|")
      val fingerprint = java.security.MessageDigest.getInstance("SHA-256")
        .digest(trace.getBytes(java.nio.charset.StandardCharsets.UTF_8)).map(b => f"${b & 255}%02x").mkString
      info(s"READTRACE P=$lanes transactions=$received sha256=$fingerprint")
      info(s"RESPONSETRACE P=$lanes transactions=$received sha256=${traceFingerprint(responses.mkString("|"))}")
    }
    private def traceFingerprint(trace: String): String = java.security.MessageDigest.getInstance("SHA-256")
      .digest(trace.getBytes(java.nio.charset.StandardCharsets.UTF_8)).map(b => f"${b & 255}%02x").mkString
  }

  if (accepts(16, true)) it should "isolate full request admission from downstream response readiness" in {
    val p = 16
    val capacity = 33
    test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 4, true, pipeline = true) })
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty, "verilator")) { dut =>
        val d = new Driver(dut, capacity, p)
        d.initialize()
        val values = (0 until capacity).map(a => a -> (a - 16)).toMap
        d.fill(values.toSeq.sortBy(_._1), load = true)
        dut.io.response.ready.poke(false.B)
        def present(tag: Int): Unit = d.present(Read(Vector.tabulate(p)(identity),
          Vector.fill(p)(true), Vector.fill(p)(true), Vector.fill(p)(0), tag))
        def expectResponse(tag: Int): Unit = {
          dut.io.response.bits.tag.expect(tag.U)
          for (lane <- 0 until p) {
            dut.io.response.bits.laneValid(lane).expect(true.B)
            dut.io.response.bits.data(lane).expect(values(lane).S)
          }
        }
        for (tag <- 0 until 4) {
          present(tag); dut.io.read.valid.poke(true.B)
          dut.io.read.ready.expect(true.B); d.step()
        }
        dut.io.read.valid.poke(false.B)
        var ticks = 0
        while (!dut.io.response.valid.peek().litToBoolean && ticks < 32) { d.step(); ticks += 1 }
        dut.io.response.valid.expect(true.B)
        present(4); dut.io.read.valid.poke(true.B)
        dut.io.read.ready.expect(false.B)
        // Toggling the downstream ready cannot admit into a full reservation
        // on this same edge. The queued fifth payload must survive that bubble.
        dut.io.response.ready.poke(true.B)
        dut.io.read.ready.expect(false.B)
        expectResponse(0); d.step()
        dut.io.read.ready.expect(true.B)
        var received = 1
        if (dut.io.response.valid.peek().litToBoolean) { expectResponse(received); received += 1 }
        d.step(); dut.io.read.valid.poke(false.B)
        while (received < 5 && ticks < 128) {
          if (dut.io.response.valid.peek().litToBoolean) { expectResponse(received); received += 1 }
          d.step(); ticks += 1
        }
        assert(received == 5, "Admission recovery must preserve every ordered reservation")
        dut.io.readBusy.expect(false.B)
      }
  }

  for ((p, slots, dual) <- Seq((32, 4, false), (32, 4, true), (16, 8, true)) if accepts(p, dual)) {
    it should s"initialize reserved requests before padding delivery or issue at P=$p slots=$slots dual=$dual" in {
      val capacity = 1025
      assert(config.MemoryPipelining.plan(true, p, if (dual) p / 2 else p, slots, capacity)
        .registerReadInitialization)
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, slots, dual, pipeline = true) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty, "verilator")) { dut =>
          val d = new Driver(dut, capacity, p)
          d.initialize()
          val values = (0 until capacity).map(i => i -> (i * 3 - 1200)).toMap
          d.fill(values.toSeq.sortBy(_._1), load = true)
          // Recycle every slot repeatedly between inactive, all-padding, mixed
          // and conflicting RAM packets. Disabled lanes carry invalid addresses;
          // live request changes after acceptance must not affect initialization.
          val requests = Vector.tabulate(4 * slots + 3) { i =>
            val active = Vector.tabulate(p)(l => i % 4 != 0 && (i % 4 != 2 || l % 3 != 0))
            val enabled = Vector.tabulate(p)(l => active(l) && i % 4 != 1 && l % 3 != 1)
            val addresses = Vector.tabulate(p)(l =>
              if (!enabled(l)) capacity else if (i % 4 == 2) 7 else (l * p + i) % capacity)
            Read(addresses, active, enabled, Vector.tabulate(p)(l => i * 17 - l * 11), i)
          }
          d.reads(requests, values, stall = true)
          d.reads(requests.reverse, values, stall = false)
          if (dut.pipelinePlan.tagOverlap > 0) {
            // Both halves include an earlier disabled copy, two different
            // banks in the same row, and duplicates across selector groups.
            val packets = Vector.tabulate(2 * slots + 1) { i =>
              val banks = dut.bankCount
              val base = (i + 1) * banks
              val addresses = Vector.tabulate(p) { l =>
                val local = l % banks
                base + (if (local == 1) 1 else if (local == 3) banks else 0)
              }
              Read(addresses, Vector.fill(p)(true), Vector.tabulate(p)(_ % banks != 0),
                Vector.fill(p)(-51), i)
            }
            d.reads(packets, values, stall = true)
          }
          // Cancel before initialization, after preparation, and during conflict
          // service. Prepared masks can remain nonzero across cancellation;
          // reused candidate validity must prevent exclusion in the next epoch.
          for (reset <- Seq(false, true); delay <- Seq(0, 1, 3, 4, 5)) {
            d.present(requests(3)); dut.io.read.valid.poke(true.B)
            dut.io.read.ready.expect(true.B); d.step(); dut.io.read.valid.poke(false.B)
            d.present(requests(1))
            for (_ <- 0 until delay) d.step()
            if (reset) dut.reset.poke(true.B) else dut.io.restart.poke(true.B)
            dut.io.response.valid.expect(false.B); d.step()
            dut.reset.poke(false.B); dut.io.restart.poke(false.B)
            dut.io.readBusy.expect(false.B)
            for (_ <- 0 until 10) { dut.io.response.valid.expect(false.B); d.step() }
            d.fill(values.toSeq.sortBy(_._1), load = true)
            d.reads(requests.take(3), values, stall = false)
          }
        }
    }
  }

  for ((p, dual) <- Seq(1 -> false, 2 -> false, 4 -> false, 8 -> false, 16 -> false, 32 -> false,
    2 -> true, 4 -> true, 8 -> true, 16 -> true, 32 -> true) if accepts(p, dual)) {
    it should s"preserve capacity, mapping, conflicts, broadcast and FIFO delivery at P=$p dual=$dual" in {
      val capacity = math.max(17, p * p + 1)
      val geometry = ActivationBanking(capacity, p)
      assert(geometry.depths.sum == capacity && geometry.depths.max - geometry.depths.min <= 1)
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 4, dual) })
        .withAnnotations(if (dual) testutil.SimulationBackend.select(Seq.empty, "verilator") else testutil.SimulationBackend.select(Seq.empty)) { dut =>
          val driver = new Driver(dut, capacity, p)
          driver.initialize()
          val values = (0 until capacity).map(i => i -> (i * 7 - 63)).toMap
          driver.fill(values.toSeq.sortBy(-_._1), load = true, bubbles = true)
          dut.io.sourceIsB.expect(false.B)
          val random = new Random(42 + p)
          val requests = Vector.tabulate(80) { i =>
            val addresses = Vector.tabulate(p) { l =>
              i % 4 match {
                case 0 => l // conflict-free
                case 1 => l * p // all bank zero, different words
                case 2 => i % capacity // duplicate broadcast
                case _ => random.nextInt(capacity)
              }
            }
            val active = Vector.tabulate(p)(l => i % 9 != 8 && (i % 5 != 3 || l % 2 == 0))
            val enabled = Vector.tabulate(p)(l => active(l) && (i + l) % 7 != 0)
            Read(addresses.indices.map(l => if (enabled(l)) addresses(l) else capacity).toVector,
              active, enabled, Vector.fill(p)(-32768), i)
          }
          driver.reads(requests, values, stall = true)
          if (p >= 2) {
            val start = driver.readCycles.size
            driver.reads(Vector(Read(Vector.tabulate(p)(_ * p), Vector.fill(p)(true), Vector.fill(p)(true),
              Vector.fill(p)(0), 89)), values, stall = false)
            val issueCycles = driver.readCycles.drop(start).map(_._1).distinct
            assert(issueCycles.size == (if (dual) p / 2 else p),
              "Same-bank addresses must use both dual ports or serialize on one bank")
            assert(issueCycles.sliding(2).forall(pair => pair.size < 2 || pair(1) == pair(0) + 1),
              "Candidate refill must sustain one physical read per port per cycle")
            val contiguousStart = driver.readCycles.size
            driver.reads(Vector(Read(Vector.tabulate(p)(identity), Vector.fill(p)(true), Vector.fill(p)(true),
              Vector.fill(p)(0), 92)), values, stall = false)
            assert(driver.readCycles.drop(contiguousStart).map(_._1).distinct.size == 1,
              "Contiguous lanes must issue together across all physical ports")
          }
          // Distinct banks can service a younger transaction while bank zero
          // continues the older fully conflicting transaction.
          if (p > 1 && !dual) {
            val start = driver.readCycles.size
            driver.reads(Vector(
              Read(Vector.tabulate(p)(_ * p), Vector.fill(p)(true), Vector.fill(p)(true), Vector.fill(p)(0), 90),
              Read(Vector.fill(p)(1), Vector.fill(p)(true), Vector.fill(p)(true), Vector.fill(p)(0), 91)), values, stall = false)
            val events = driver.readCycles.drop(start)
            assert(events.find(_._2 == 1).get._1 <= events.find(_._2 == (p - 1) * p).get._1)
          }
        }
    }

    it should s"track real write commits and fence whole-buffer ownership at P=$p dual=$dual" in {
      val capacity = 4 * p * p + 1
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 2, dual) })
        .withAnnotations(if (dual) testutil.SimulationBackend.select(Seq.empty, "verilator") else testutil.SimulationBackend.select(Seq.empty)) { dut =>
          val d = new Driver(dut, capacity, p)
          d.initialize()
          val source = (0 until capacity).map(a => a -> (a - 31)).toMap
          d.fill(source.toSeq.sortBy { case (a, _) => (a % p, a / p) }, load = true)
          d.configure(p, load = false)
          val r = Read(Vector.tabulate(p)(_ * p), Vector.fill(p)(true), Vector.fill(p)(true), Vector.fill(p)(0), 123)
          d.present(r); dut.io.read.valid.poke(true.B); dut.io.response.ready.poke(false.B)
          dut.io.read.ready.expect(true.B); d.step(); dut.io.read.valid.poke(false.B)
          d.presentWrite((0 until p).map(l => l * p -> (900 + l)), last = true)
          dut.io.write.valid.poke(true.B); dut.io.write.ready.expect(true.B)
          dut.io.committed.expect(0.U)
          d.step(); dut.io.write.valid.poke(false.B)
          dut.io.enqueued.expect(p.U); dut.io.committed.expect(0.U)
          val writeCycles = dut.pipelinePlan.additionalWriteLatency + 1 +
            (dut.bankCount - 1) * dut.pipelinePlan.writeRefillInterval
          for (_ <- 0 until (writeCycles max (2 * p + 8))) {
            dut.io.sourceIsB.expect(false.B); dut.io.completed.expect(false.B); d.step()
          }
          dut.io.committed.expect(p.U); dut.io.writeActive.expect(true.B)
          dut.io.response.valid.expect(true.B); dut.io.read.ready.expect(false.B)
          for (l <- 0 until p) dut.io.response.bits.data(l).expect(source(l * p).S)
          dut.io.response.ready.poke(true.B); d.step()
          var ticks = 0
          while (!dut.io.completed.peek().litToBoolean && ticks < 10) { d.step(); ticks += 1 }
          dut.io.completed.expect(true.B); dut.io.sourceIsB.expect(true.B); d.step()
          val output = (0 until p).map(l => l * p -> (900 + l)).toMap
          d.reads(Vector(r.copy(tag = 124)), output, stall = false)
          d.fill(Seq(2 -> -999), load = false)
          dut.io.sourceIsB.expect(false.B)
          d.reads(Vector(Read(Vector.fill(p)(2), Vector.fill(p)(true), Vector.fill(p)(true), Vector.fill(p)(0), 125)), Map(2 -> -999), stall = false)
        }
    }

    it should s"retain channel-spaced addresses and cancel queues on reset/restart at P=$p dual=$dual" in {
      val capacity = math.max(31, p * p + 1)
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 4, dual) })
        .withAnnotations(if (dual) testutil.SimulationBackend.select(Seq.empty, "verilator") else testutil.SimulationBackend.select(Seq.empty)) { dut =>
          val d = new Driver(dut, capacity, p)
          d.initialize()
          val addresses = (0 until 9) ++ (16 until 25)
          for (reset <- Seq(false, true); delay <- 0 to 7) {
            val values = addresses.zipWithIndex.map { case (a, i) => a -> (i - 9 + (if (reset) 40 else 0)) }.toMap
            d.fill(addresses.map(a => a -> values(a)), load = true)
            val reads = addresses.grouped(p).zipWithIndex.map { case (group, i) =>
              Read(Vector.tabulate(p)(l => group.lift(l).getOrElse(capacity)),
                Vector.tabulate(p)(_ < group.size), Vector.tabulate(p)(_ < group.size), Vector.fill(p)(0), i)
            }.toVector
            d.reads(reads, values, stall = true)
            d.configure(p, load = false)
            d.present(reads.head); dut.io.read.valid.poke(true.B); d.step(); dut.io.read.valid.poke(false.B)
            dut.io.response.ready.poke(false.B)
            d.presentWrite((0 until p).map(l => l * p -> (50 + l)), last = true)
            dut.io.write.valid.poke(true.B); d.step(); dut.io.write.valid.poke(false.B)
            for (_ <- 0 until delay) d.step()
            if (reset) dut.reset.poke(true.B) else dut.io.restart.poke(true.B)
            dut.io.response.valid.expect(false.B)
            d.step()
            dut.reset.poke(false.B); dut.io.restart.poke(false.B)
            dut.io.sourceFull.expect(false.B); dut.io.sourceIsB.expect(false.B)
            dut.io.readBusy.expect(false.B); dut.io.writeActive.expect(false.B)
            dut.io.committed.expect(0.U); dut.io.enqueued.expect(0.U)
            for (_ <- 0 until 5) { dut.io.response.valid.expect(false.B); dut.io.completed.expect(false.B); d.step() }
          }
        }
    }

    it should s"handle capacity smaller than P with inaccessible empty partitions at P=$p dual=$dual" in {
      test(Verification.withEnabled(true) { new ObservedBankedMemory(1, p, 1, dual) })
        .withAnnotations(if (dual) testutil.SimulationBackend.select(Seq.empty, "verilator") else testutil.SimulationBackend.select(Seq.empty)) { dut =>
          val d = new Driver(dut, 1, p); d.initialize()
          d.fill(Seq(0 -> -123), load = true)
          d.reads(Vector.tabulate(7)(i => Read(Vector.fill(p)(0), Vector.fill(p)(true), Vector.fill(p)(true), Vector.fill(p)(0), i)), Map(0 -> -123), stall = true)
        }
    }
  }

  for ((p, dual, depth) <- Seq((8, false, 4), (16, false, 4), (16, true, 4), (32, true, 4), (32, true, 8))
       if accepts(p, dual)) {
    it should s"refill conflicting write candidates from registered reservations at P=$p dual=$dual slots=$depth" in {
      val bankCount = if (dual) p / 2 else p
      val capacity = p * bankCount + 1
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, depth, dual, pipeline = true) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty, "verilator")) { dut =>
          val d = new Driver(dut, capacity, p)
          d.initialize()
          for (repeat <- 0 until 2) {
            d.configure(p, load = repeat == 0)
            d.presentWrite((0 until p).map(l => (l * bankCount) -> (repeat * 1000 + l)), last = true)
            dut.io.write.valid.poke(true.B); dut.io.write.ready.expect(true.B)
            d.step(); dut.io.write.valid.poke(false.B)
            val start = d.writeOps.size
            var ticks = 0
            var issues = Vector.empty[Int]
            while (!dut.io.completed.peek().litToBoolean && ticks < 4 * p + 16) {
              if ((0 until 2 * p).exists(i => dut.probe.write(i).peek().litToBoolean)) issues :+= ticks
              d.step(); ticks += 1
            }
            dut.io.completed.expect(true.B); dut.io.committed.expect(p.U)
            assert(d.writeOps.size - start == p)
            assert(issues.size == bankCount)
            assert(issues.sliding(2).forall(pair => pair.size < 2 || pair(1) == pair(0) + dut.pipelinePlan.writeRefillInterval),
              "A conflicting group must refill only after registered reservation clears")
            info(s"CONSERVATIVE-WRITE P=$p dual=$dual slots=$depth repeat=$repeat cycles=$ticks issues=${issues.mkString(",")}")
            d.step()
            // An empty fabric must never replay stale candidate payloads.
            for (_ <- 0 until 8) {
              assert(!(0 until 2 * p).exists(i => dut.probe.write(i).peek().litToBoolean))
              d.step()
            }
          }
        }
    }
  }

  for (p <- Seq(2, 4, 8, 16, 32); dual <- Seq(false, true) if accepts(p, dual)) {
    it should s"sustain physical write commands across packet retirement at P=$p dual=$dual" in {
      val packets = 16
      val capacity = packets * p
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 4, dual, pipeline = true) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty, "verilator")) { dut =>
          val d = new Driver(dut, capacity, p)
          d.initialize(); d.configure(capacity, load = true)
          var sent = 0; var ticks = 0; var service = Vector.empty[Int]
          while (!dut.io.completed.peek().litToBoolean && ticks < 256) {
            if (sent < packets) d.presentWrite((0 until p).map(l => (sent * p + l) -> (sent * p + l - 100)),
              last = sent == packets - 1)
            dut.io.write.valid.poke((sent < packets).B)
            if (sent < packets && dut.io.write.ready.peek().litToBoolean) sent += 1
            val commits = (0 until 2 * p).count(i => dut.probe.write(i).peek().litToBoolean)
            if (commits > 0) { assert(commits == p); service :+= ticks }
            d.step(); ticks += 1
          }
          assert(sent == packets && service.size == packets)
          assert(service.head == 1 + dut.pipelinePlan.additionalWriteLatency)
          assert(service.sliding(2).forall(pair => pair(1) == pair(0) + 1),
            "Queued next packet must issue without a head-change bubble")
          assert(d.writeOps.map { case (_, a, v) => a -> v }.toMap ==
            (0 until capacity).map(a => a -> (a - 100)).toMap)
          assert(d.writeOps.size == capacity)
          dut.io.committed.expect(capacity.U)
          dut.io.sourceIsB.expect(false.B)
          dut.io.completed.expect(true.B)
          info(s"WRITE-PIPELINE P=$p dual=$dual packets=$packets cycles=$ticks physical_writes=${d.writeOps.size} consecutive_issue_cycles=${service.size}")
        }
    }
  }

  for (p <- Seq(16, 32); dual <- Seq(false, true); capacity <- Seq(2 * p + 1, 4 * p * p + 1) if accepts(p, dual)) {
    it should s"measure read throughput with held response reservations at P=$p dual=$dual capacity=$capacity" in {
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 4, dual, pipeline = true) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty, "verilator")) { dut =>
          val d = new Driver(dut, capacity, p); d.initialize()
          val values = (0 until capacity).map(a => a -> (a - p)).toMap
          d.fill(values.toSeq.sortBy(_._1), load = true)
          val start = d.readCycles.size
          var sent = 0; var received = 0; var ticks = 0
          val acceptedAt = scala.collection.mutable.ArrayBuffer.empty[Int]
          val responseLatencies = scala.collection.mutable.ArrayBuffer.empty[Int]
          dut.io.response.ready.poke(true.B)
          while (received < 32 && ticks < 256) {
            d.present(Read(Vector.tabulate(p)(identity), Vector.fill(p)(true), Vector.fill(p)(true),
              Vector.fill(p)(0), sent))
            dut.io.read.valid.poke((sent < 32).B)
            if (sent < 32 && dut.io.read.ready.peek().litToBoolean) {
              acceptedAt += ticks
              sent += 1
            }
            if (dut.io.response.valid.peek().litToBoolean) {
              assert(received < acceptedAt.size, "Response must own an accepted request")
              responseLatencies += ticks - acceptedAt(received)
              dut.io.response.bits.tag.expect(received.U)
              for (l <- 0 until p) {
                dut.io.response.bits.laneValid(l).expect(true.B)
                dut.io.response.bits.data(l).expect(values(l).S)
              }
              received += 1
            }
            d.step(); ticks += 1
          }
          assert(sent == 32 && received == 32)
          assert(responseLatencies.head == 3 + dut.pipelinePlan.additionalReadLatency)
          val issues = d.readCycles.drop(start)
          for (address <- 0 until p) assert(issues.count(_._2 == address) == 32)
          dut.io.read.valid.poke(false.B); dut.io.readBusy.expect(false.B)
          val service = issues.map(_._1).distinct
          info(s"RESPONSE-PIPELINE P=$p dual=$dual capacity=$capacity transactions=$received cycles=$ticks physical_reads=${issues.size} issue_span=${service.last-service.head+1} issue_cycles=${service.size} first_response_latency=${responseLatencies.head} min_response_latency=${responseLatencies.min} max_response_latency=${responseLatencies.max}")
        }
    }
  }

  for ((p, dual) <- Seq(16 -> false, 16 -> true, 32 -> true) if accepts(p, dual)) {
    it should s"track sparse port completion metadata through queued conflicts at P=$p dual=$dual" in {
      val bankCount = if (dual) p / 2 else p
      val active = (0 until p).filter(l => if (l < p / 2) l % 3 != 1 else l % 5 == 0)
      val packets = 6
      val capacity = packets * active.size * bankCount + 1
      val values = (0 until packets).flatMap { packet => active.indices.map { i =>
        val ordinal = packet * active.size + i
        (ordinal * bankCount + packet % 2) -> (ordinal - 40)
      }}.toMap
      test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 4, dual, pipeline = true) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty, "verilator")) { dut =>
          val d = new Driver(dut, capacity, p); d.initialize(); d.configure(values.size, load = true)
          var sent = 0; var ticks = 0; var stalls = 0
          while (!dut.io.completed.peek().litToBoolean && ticks < 2048) {
            for (l <- 0 until p) {
              val index = active.indexOf(l)
              val ordinal = sent * active.size + (index max 0)
              dut.io.write.bits.enable(l).poke((index >= 0).B)
              dut.io.write.bits.address(l).poke((ordinal * bankCount + sent % 2).U)
              dut.io.write.bits.data(l).poke((ordinal - 40).S)
            }
            dut.io.write.bits.last.poke((sent == packets - 1).B)
            dut.io.write.valid.poke((sent < packets).B)
            if (sent < packets) {
              if (dut.io.write.ready.peek().litToBoolean) sent += 1 else stalls += 1
            }
            d.step(); ticks += 1
          }
          assert(sent == packets && stalls > 0, "Conflict stream must fill the write reservations")
          assert(d.writeOps.size == values.size)
          assert(d.writeOps.map { case (_, a, v) => a -> v }.toMap == values)
          dut.io.committed.expect(values.size.U); dut.io.completed.expect(true.B)
          dut.io.write.valid.poke(false.B); d.step()
          val requests = Vector.tabulate(packets) { packet =>
            Read(Vector.tabulate(p) { l =>
              val index = active.indexOf(l)
              if (index < 0) capacity else (packet * active.size + index) * bankCount + packet % 2
            }, Vector.tabulate(p)(active.contains), Vector.tabulate(p)(active.contains), Vector.fill(p)(0), packet)
          }
          d.reads(requests, values, stall = true)
          // A disabled first occurrence may still name the same row as later
          // enabled lanes. Both port halves must issue each unique row once.
          val before = d.readCycles.size
          val broadcast = Read(Vector.tabulate(p)(l => (l % 4) * bankCount),
            Vector.fill(p)(true), Vector.tabulate(p)(l => l % bankCount != 0), Vector.fill(p)(-91), 101)
          d.reads(Vector(broadcast), values, stall = false)
          val clocks = d.readCycles.drop(before).map(_._1).distinct
          assert(clocks.size == 4 && clocks.last - clocks.head == 3,
            "Broadcast conflicts must refill every cycle without losing duplicates")
          info(s"SPARSE-WRITE-COMPLETION P=$p dual=$dual packets=$packets mask=${active.mkString(",")} cycles=$ticks input_stalls=$stalls physical_writes=${d.writeOps.size}")
        }
    }
  }

  for (p <- Seq(8, 16) if accepts(p, false)) {
  it should s"classify sparse broadcast and conflicting requests at P=$p dual=false slots=8" in {
    val capacity = 257
    test(Verification.withEnabled(true) { new ObservedBankedMemory(capacity, p, 8, pipeline = true) })
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty, "verilator")) { dut =>
        assert(dut.pipelinePlan.registerReadClassification)
        val d = new Driver(dut, capacity, p); d.initialize()
        val values = (0 until capacity).map(a => a -> (2 * a - 200)).toMap
        d.fill(values.toSeq.sortBy(_._1), load = true)
        val requests = Vector.tabulate(64) { i =>
          val valid = Vector.tabulate(p)(l => i % 7 != 0 && (l + i) % 5 != 0)
          val enabled = Vector.tabulate(p)(l => valid(l) && (l + i) % 3 != 0)
          Read(Vector.tabulate(p) { l =>
            if (!enabled(l)) capacity else (if (i % 3 == 0) i % 4 else l) * p + i % p
          }, valid, enabled, Vector.fill(p)(-1234), i)
        }
        d.reads(requests, values, stall = true)

        // A completed write side still cannot switch buffers while a read
        // reservation spans classification, RAM service and stalled delivery.
        d.configure(p, load = false)
        val conflict = Read(Vector.tabulate(p)(_ * p), Vector.fill(p)(true),
          Vector.fill(p)(true), Vector.fill(p)(0), 99)
        d.present(conflict); dut.io.response.ready.poke(false.B)
        dut.io.read.valid.poke(true.B); dut.io.read.ready.expect(true.B)
        d.step(); dut.io.read.valid.poke(false.B)
        val output = (0 until p).map(l => l * p -> (900 + l)).toMap
        d.presentWrite(output.toSeq.sortBy(_._1), last = true)
        dut.io.write.valid.poke(true.B); dut.io.write.ready.expect(true.B)
        d.step(); dut.io.write.valid.poke(false.B)
        // Hold ownership until both the physical writes and the stalled read are ready.
        val writeStart = d.writeOps.size
        val drainStart = d.cycle
        while ((dut.io.committed.peek().litValue < p || !dut.io.response.valid.peek().litToBoolean) &&
          d.cycle - drainStart < 4 * p + 16) {
          dut.io.sourceIsB.expect(false.B); dut.io.completed.expect(false.B); d.step()
        }
        dut.io.sourceIsB.expect(false.B); dut.io.completed.expect(false.B)
        assert(d.writeOps.drop(writeStart) == output.toSeq.sortBy(_._1).map { case (a, v) => (1, a, v) })
        info(s"CONFLICT P=$p drainStart=$drainStart physicalWrites=${d.writeCycles.drop(writeStart).mkString(",")}")
        dut.io.committed.expect(p.U); dut.io.readBusy.expect(true.B)
        dut.io.response.valid.expect(true.B); dut.io.response.bits.tag.expect(99.U)
        for (l <- 0 until p) dut.io.response.bits.data(l).expect(values(l * p).S)
        dut.io.response.ready.poke(true.B); d.step()
        var ticks = 0
        while (!dut.io.completed.peek().litToBoolean && ticks < 10) { d.step(); ticks += 1 }
        dut.io.completed.expect(true.B); dut.io.sourceIsB.expect(true.B); d.step()
        d.reads(Vector(conflict.copy(tag = 100)), output, stall = true)
      }
  }

  }

  if (accepts(4, false)) it should "keep every bank busy across request boundaries with preparation enabled" in {
    test(Verification.withEnabled(true) { new ObservedBankedMemory(17, 4, 4, pipeline = true) })
      .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
        val d = new Driver(dut, 17, 4)
        d.initialize()
        val values = (0 until 17).map(a => a -> (a - 8)).toMap
        d.fill(values.toSeq.sortBy(_._1), load = true)
        val start = d.readCycles.size
        var sent = 0; var received = 0; var ticks = 0
        dut.io.response.ready.poke(true.B)
        while (received < 32 && ticks < 256) {
          d.present(Read(Vector(0, 1, 2, 3), Vector.fill(4)(true), Vector.fill(4)(true), Vector.fill(4)(0), sent))
          dut.io.read.valid.poke((sent < 32).B)
          if (sent < 32 && dut.io.read.ready.peek().litToBoolean) sent += 1
          if (dut.io.response.valid.peek().litToBoolean) {
            dut.io.response.bits.tag.expect(received.U)
            for (l <- 0 until 4) {
              dut.io.response.bits.data(l).expect(values(l).S)
              dut.io.response.bits.laneValid(l).expect(true.B)
            }
            received += 1
          }
          d.step(); ticks += 1
        }
        assert(sent == 32 && received == 32)
        for (bank <- 0 until 4) {
          val issues = d.readCycles.drop(start).filter(_._2 == bank).map(_._1)
          assert(issues.size == 32)
          assert(issues.sliding(2).forall(p => p(1) == p(0) + 1),
            "Preparation must not insert arbitration bubbles between transactions")
        }
        dut.io.read.valid.poke(false.B)
        dut.io.readBusy.expect(false.B)
        info(s"PIPELINE-THROUGHPUT transactions=$received cycles=$ticks reads=${d.readCycles.size-start} consecutive_issues_per_bank=32")
      }
  }

  for (depth <- Seq(1, 8) if accepts(4, false)) {
    it should s"preserve reservation wraparound with request-slot depth=$depth" in {
      test(Verification.withEnabled(true) { new ObservedBankedMemory(17, 4, depth, pipeline = true) })
        .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
          val d = new Driver(dut, 17, 4)
          d.initialize()
          val values = (0 until 17).map(a => a -> (a - 8)).toMap
          d.fill(values.toSeq.sortBy(_._1), load = true)
          val requests = Vector.tabulate(40) { i =>
            Read(Vector.tabulate(4)(l => if (i % 2 == 0) l * 4 else i % 17),
              Vector.fill(4)(true), Vector.fill(4)(true), Vector.fill(4)(0), i)
          }
          d.reads(requests, values, stall = true)
          for (delay <- Seq(0, 1, 2)) {
            d.present(requests.head)
            dut.io.read.valid.poke(true.B); d.step(); dut.io.read.valid.poke(false.B)
            for (_ <- 0 until delay) d.step()
            dut.io.restart.poke(true.B); dut.io.response.valid.expect(false.B); d.step()
            dut.io.restart.poke(false.B); dut.io.readBusy.expect(false.B)
            d.fill(values.toSeq.sortBy(_._1), load = true)
            d.reads(requests.take(9), values, stall = true)
          }
        }
    }
  }

  for (p <- Seq(2, 4, 8) if contracts) {
    it should s"emit P shared dual-port banks across both buffers at P=$p" in {
      val dir = s"build/banked-activation/rtl/dual-p$p"
      val circuit = (new ChiselStage).emitChirrtl(Verification.withEnabled(false) {
        new BankedActivationMemory(17, p, 8, 4, dualPortActivation = true)
      }, Array("--target-dir", dir))
      assert("inst memory[AB]_dual_[0-9]+ of DualPortRAM".r.findAllIn(circuit).size == p)
      assert(ActivationBanking(17, p / 2).depths.sum == 17)
      assert(!circuit.contains("of ActivationBank"))
      assert(!circuit.contains(" seen"), "Verification bitmap leaked into production RTL")
      intercept[IllegalArgumentException] {
        (new ChiselStage).emitChirrtl(new BankedActivationMemory(17, 1, 8, dualPortActivation = true))
      }
    }
  }

  if (contracts) it should "emit exactly 2P bank instances and no runtime banking dividers for P=1/2/4/8/16" in {
    for (p <- Seq(1, 2, 4, 8, 16)) {
      val dir = s"build/banked-activation/rtl/p$p"
      val circuit = (new ChiselStage).emitChirrtl(Verification.withEnabled(false) {
        new BankedActivationMemory(17, p, 8, 2)
      }, Array("--target-dir", dir))
      val instances = circuit.linesIterator.map(_.takeWhile(_ != '@').trim)
        .filter(_.matches("inst memory[AB]_bank_[0-9]+ of ActivationBank(?:_[0-9]+)?")).toVector
      assert(instances.size == 2 * p, instances.mkString("\n"))
      // Raw CHIRRTL still has one definition per bank, before deduplication.
      // Count actual RAM rows rather than relying only on the host geometry.
      val depths = "smem ram : SInt<8> \\[([0-9]+)\\]".r
        .findAllMatchIn(circuit).map(_.group(1).toInt).toVector
      assert(depths.sorted == Vector.fill(2)(ActivationBanking(17, p).depths).flatten.sorted)
      assert(depths.sum == 34, "Activation storage was replicated instead of partitioned")
      assert(!circuit.contains("div(") && !circuit.contains("rem("))
      val sv = (new ChiselStage).emitSystemVerilog(Verification.withEnabled(false) {
        new BankedActivationMemory(17, p, 8, 2)
      }, Array("--target-dir", dir))
      assert("ActivationBank(?:_[0-9]+)? memory[AB]_bank_[0-9]+ \\(".r.findAllIn(sv).size == 2 * p)
      assert(ActivationBanking(17, p).depths.sum == 17)
      assert(!sv.contains("TensorMemory"))
      assert(!sv.contains(" seen"), "Verification bitmap leaked into production RTL")
    }
    for (p <- Seq(0, 3, 6)) intercept[IllegalArgumentException] { ActivationBanking(17, p) }
    intercept[IllegalArgumentException] { (new ChiselStage).emitChirrtl(new BankedActivationMemory(17, 3, 8)) }
  }

  if (contracts) it should "preserve one-cycle physical bank read latency" in {
    test(new ActivationBank(3, 16)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.readEnable.poke(false.B); dut.io.readRow.poke(0.U)
      dut.io.writeEnable.poke(true.B); dut.io.writeRow.poke(2.U); dut.io.writeData.poke((-32768).S)
      dut.clock.step(); dut.io.writeEnable.poke(false.B)
      dut.io.readEnable.poke(true.B); dut.io.readRow.poke(2.U)
      dut.clock.step(); dut.io.readValid.expect(true.B); dut.io.readData.expect((-32768).S)
      dut.io.readEnable.poke(false.B); dut.clock.step(); dut.io.readValid.expect(false.B)
    }
  }

  if (contracts) it should "adapt a buffered P=1 response to the legacy one-cycle acceptance contract" in {
    test(new ScalarBankedHarness(3)).withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
      dut.io.configure.valid.poke(true.B); dut.io.configure.bits.load.poke(true.B)
      dut.io.configure.bits.length.poke(3.U); dut.io.write.valid.poke(false.B)
      dut.io.write.bits.enable(0).poke(true.B); dut.io.write.bits.address(0).poke(0.U)
      dut.io.write.bits.data(0).poke(0.S); dut.io.write.bits.last.poke(false.B)
      dut.io.scalar.request.poke(false.B); dut.io.scalar.address(0).poke(2.U)
      dut.io.scalar.enable(0).poke(true.B); dut.io.scalar.release.poke(false.B)
      dut.clock.step(); dut.io.configure.valid.poke(false.B)
      for (address <- 0 until 3) {
        dut.io.write.valid.poke(true.B); dut.io.write.bits.address(0).poke(address.U)
        dut.io.write.bits.data(0).poke((address - 14).S); dut.io.write.bits.last.poke((address == 2).B)
        var wait = 0
        while (!dut.io.write.ready.peek().litToBoolean && wait < 20) { dut.clock.step(); wait += 1 }
        dut.io.write.ready.expect(true.B); dut.clock.step()
      }
      dut.io.write.valid.poke(false.B)
      var wait = 0
      while (!dut.io.completed.peek().litToBoolean && wait < 20) { dut.clock.step(); wait += 1 }
      dut.io.completed.expect(true.B); dut.clock.step()
      for ((address, enabled) <- Seq((2, true), (0, true), (3, false))) {
        dut.io.scalar.address(0).poke(address.U); dut.io.scalar.enable(0).poke(enabled.B)
        dut.io.scalar.request.poke(true.B)
        wait = 0
        while (!dut.io.scalar.ready.peek().litToBoolean && wait < 30) {
          dut.io.scalar.dataValid.expect(false.B); dut.clock.step(); wait += 1
        }
        assert(wait > 0 && wait < 30)
        dut.io.scalar.ready.expect(true.B); dut.io.scalar.dataValid.expect(false.B)
        dut.clock.step(); dut.io.scalar.request.poke(false.B)
        dut.io.scalar.dataValid.expect(true.B)
        dut.io.scalar.data(0).expect((if (enabled) address - 14 else 0).S)
        dut.clock.step(); dut.io.scalar.dataValid.expect(false.B)
      }
      dut.io.scalar.release.poke(true.B); dut.io.release.expect(true.B)
    }
  }

  for (p <- Seq(1, 2, 4, 8); invalid <- Seq("read", "write", "duplicate", "length", "duplicate-packet")
       if (invalid != "duplicate-packet" || p > 1) && accepts(p, false)) {
    it should s"reject invalid $invalid transactions at P=$p" in {
      intercept[ChiselAssertionError] {
        test(Verification.withEnabled(true) { new ObservedBankedMemory(17, p, 2) })
          .withAnnotations(testutil.SimulationBackend.select(Seq.empty)) { dut =>
            val d = new Driver(dut, 17, p); d.initialize()
            if (invalid == "length") {
              dut.io.configure.valid.poke(true.B); dut.io.configure.bits.load.poke(true.B)
              dut.io.configure.bits.length.poke(18.U); d.step()
            } else if (invalid == "read") {
              d.fill(Seq(0 -> 12), load = true)
              d.present(Read(Vector.fill(p)(17), Vector.fill(p)(true), Vector.fill(p)(true), Vector.fill(p)(0), 0))
              dut.io.read.valid.poke(true.B); d.step()
            } else {
              d.configure(2, load = true)
              val values = if (invalid == "duplicate-packet") Seq(0 -> 7, 0 -> 9)
                           else Seq((if (invalid == "write") 17 else 0) -> 7)
              d.presentWrite(values, last = invalid == "duplicate-packet")
              dut.io.write.valid.poke(true.B); d.step()
              d.presentWrite(Seq(0 -> 9), last = true); d.step()
            }
          }
      }
    }
  }
}

// Keep the original suite name for the cross-configuration contracts. Select
// memory.BankedActivationMemory*Spec to run the entire original coverage locally.
class BankedActivationMemorySpec
  extends BankedActivationMemoryBehaviors((_, _) => false, contracts = true)
class BankedActivationMemoryP1P2Spec
  extends BankedActivationMemoryBehaviors((p, _) => p <= 2)
class BankedActivationMemoryP4Spec
  extends BankedActivationMemoryBehaviors((p, _) => p == 4)
class BankedActivationMemoryP8Spec
  extends BankedActivationMemoryBehaviors((p, _) => p == 8)
class BankedActivationMemoryP16Spec
  extends BankedActivationMemoryBehaviors((p, _) => p == 16)
class BankedActivationMemoryP32SinglePortSpec
  extends BankedActivationMemoryBehaviors((p, dual) => p == 32 && !dual)
class BankedActivationMemoryP32DualPortSpec
  extends BankedActivationMemoryBehaviors((p, dual) => p == 32 && dual)
