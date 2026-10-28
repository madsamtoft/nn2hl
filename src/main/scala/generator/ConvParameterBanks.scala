package generator

import chisel3._
import chisel3.util._
import config.{Profiling, HardwareConfig}
import HardwareConfig._
import control.Window
import interfaces._
import memory.ParameterMemory
import java.nio.file.Paths
import stream.TensorStream.counterWidth

object ConvParameterBanks {
  val directory = Paths.get("generated/parameters/conv")
  // Channel banking preserves spatial kernel reuse. Each parameter occurs once.
  def partition(values: Vector[BigInt], channels: Int, taps: Int, p: Int): Vector[Vector[BigInt]] =
    LinearParameterBanks.partition(values, channels, taps, p)
}

class ConvParameterTraffic(p: Int) extends Bundle {
  val weights = UInt(log2Ceil(p + 1).W)
  val biases = UInt(log2Ceil(p + 1).W)
  val broadcasts = UInt(log2Ceil(p + 1).W)
  val waits = UInt(log2Ceil(p + 1).W)
}

/** Shared channel-partitioned synchronous ROMs. Arbitrate only ready scalar
  * recipients, broadcasting equal addresses. A grant IS scalar acceptance;
  * ROM data and registered bank selection arrive on its following clock.
  * Conv's existing hold registers protect responses across output stalls.
  * No activation/parameter prefetch or extra arithmetic pipeline is introduced.
  */
class ConvParameterDelivery(pattern: Window, p: Int, weights: Vector[BigInt], biases: Vector[BigInt]) extends Module {
  require(p > 0 && isPow2(p))
  require(weights.size == pattern.outChannels * pattern.taps && biases.size == pattern.outChannels)
  val io = IO(new Bundle {
    val in = Flipped(Vec(p, new TraversalStreamPort(1, activationBitWidth)))
    val out = Vec(p, new TraversalStreamPort(1, activationBitWidth))
    val parameters = Output(Vec(p, new ScalarParameterResponse(weightBitWidth, biasBitWidth)))
  })
  val traffic = if (Profiling.enabled) Some(IO(Output(new ConvParameterTraffic(p)))) else None
  private val plane = pattern.outputHeight * pattern.outputWidth
  private val banks = p min (1 << log2Ceil(pattern.outChannels))
  private val bankBits = log2Ceil(banks)
  private val rowCount = (pattern.outChannels + banks - 1) / banks
  class Address extends Bundle {
    val weight = UInt(counterWidth(rowCount * pattern.taps).W)
    val bias = UInt(counterWidth(rowCount).W)
    val first = Bool()
  }
  val addresses = Wire(Vec(p, new Address))
  val channels = Wire(Vec(p, UInt(counterWidth(pattern.outChannels + p).W)))
  val requests = Wire(Vec(p, Bool()))
  val grants = Wire(Vec(p, Bool()))
  val bankData = Wire(Vec(banks, new ScalarParameterResponse(weightBitWidth, biasBitWidth)))
  val weightReads = if (Profiling.enabled) Some(Wire(Vec(banks, Bool()))) else None
  val biasReads = if (Profiling.enabled) Some(Wire(Vec(banks, Bool()))) else None
  val matches = Wire(Vec(banks, Vec(p, Bool())))
  for (l <- 0 until p) {
    val initialChannel = (l min (pattern.outputs - 1)) / plane
    val channel = RegInit(initialChannel.U(counterWidth(pattern.outChannels + p).W))
    val position = RegInit((l % plane).U(counterWidth(plane).W))
    val address = RegInit(((initialChannel / banks) * pattern.taps).U(counterWidth(rowCount * pattern.taps).W))
    val base = RegInit(((initialChannel / banks) * pattern.taps).U(counterWidth(rowCount * pattern.taps).W))
    val nextPosition = position +& (p % plane).U
    val carry = nextPosition >= plane.U
    val nextChannel = (channel +& (p / plane).U) +& carry.asUInt
    addresses(l).weight := address
    addresses(l).bias := channel >> bankBits
    addresses(l).first := io.in(l).bits.first
    channels(l) := channel
    // Reset qualifies acceptance after arbitration, so stage-reset decoding
    // does not traverse the winner selection and broadcast network.
    requests(l) := io.in(l).valid && io.out(l).ready
    grants(l) := matches.map(_(l)).reduce(_ || _) && !reset.asBool
    io.out(l).bits := io.in(l).bits
    io.out(l).valid := grants(l)
    io.in(l).ready := grants(l)
    val selectedBank = if (banks == 1) 0.U else channel(bankBits - 1, 0)
    val responseBank = RegEnable(selectedBank, 0.U, grants(l))
    io.parameters(l) := bankData(responseBank)
    when(grants(l)) {
      assert(channel < pattern.outChannels.U)
      when(io.in(l).bits.endGroup) {
        val nextBase = (nextChannel >> bankBits) * pattern.taps.U
        position := Mux(carry, nextPosition - plane.U, nextPosition)
        channel := nextChannel
        base := nextBase
        address := nextBase
      }.otherwise { address := address + 1.U }
    }
    // Within one channel every window starts at exactly the same kernel row.
    when(grants(l) && io.in(l).bits.first) { assert(address === base) }
  }
  val weightPartitions = ConvParameterBanks.partition(weights, pattern.outChannels, pattern.taps, banks)
  val biasPartitions = ConvParameterBanks.partition(biases, pattern.outChannels, 1, banks)
  // Compare registered addresses before winner selection. Broadcast must not
  // wait for a wide RR data mux followed by another address comparator on the
  // scalar-accept/DSP-enable path. These static pair matches are shared by banks.
  val sameAddress = (0 until p).map(l => (0 until p).map { k =>
    if (l == k) true.B else addresses(l).weight === addresses(k).weight
  })
  for (b <- 0 until banks) {
    if (weightPartitions(b).nonEmpty) {
      val arbiter = Module(new RRArbiter(new Address, p))
      val selected = VecInit((0 until p).map { k =>
        arbiter.io.in(k).valid && arbiter.io.chosen === k.U
      })
      for (l <- 0 until p) {
        val bank = if (banks == 1) 0.U else channels(l)(bankBits - 1, 0)
        arbiter.io.in(l).valid := requests(l) && bank === b.U
        arbiter.io.in(l).bits := addresses(l)
        matches(b)(l) := arbiter.io.in(l).valid && (0 until p).map { k =>
          selected(k) && sameAddress(l)(k)
        }.reduce(_ || _)
      }
      // Freeze round-robin history during reset, as with reset-masked requests.
      // Candidate selection above must not depend on this acceptance gate.
      arbiter.io.out.ready := !reset.asBool
      val weightMem = Module(new ParameterMemory(weightBitWidth, weightPartitions(b).size,
        LinearParameterBanks.file(weightPartitions(b), weightBitWidth, ConvParameterBanks.directory)))
      val biasMem = Module(new ParameterMemory(biasBitWidth, biasPartitions(b).size,
        LinearParameterBanks.file(biasPartitions(b), biasBitWidth, ConvParameterBanks.directory)))
      weightMem.io.clock := clock; biasMem.io.clock := clock
      weightMem.io.enable := arbiter.io.out.fire
      weightMem.io.address := arbiter.io.out.bits.weight
      biasMem.io.enable := arbiter.io.out.fire && arbiter.io.out.bits.first
      biasMem.io.address := arbiter.io.out.bits.bias
      bankData(b).weight := weightMem.io.data.asSInt
      bankData(b).bias := biasMem.io.data.asSInt
      weightReads.foreach(_(b) := weightMem.io.enable)
      biasReads.foreach(_(b) := biasMem.io.enable)
      when(weightMem.io.enable) { assert(weightMem.io.address < weightPartitions(b).size.U) }
      when(biasMem.io.enable) { assert(biasMem.io.address < biasPartitions(b).size.U) }
    } else {
      matches(b).foreach(_ := false.B)
      bankData(b) := 0.U.asTypeOf(bankData(b))
      weightReads.foreach(_(b) := false.B); biasReads.foreach(_(b) := false.B)
    }
  }
  traffic.foreach { t =>
    t.weights := PopCount(weightReads.get)
    t.biases := PopCount(biasReads.get)
    t.broadcasts := PopCount(grants) - PopCount(weightReads.get)
    t.waits := Mux(reset.asBool, 0.U, PopCount(requests.zip(grants).map { case (r, g) => r && !g }))
  }
}
