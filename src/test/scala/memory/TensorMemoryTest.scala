package memory

import chisel3._
import chiseltest._
import chiseltest.simulator.{VerilatorBackendAnnotation, WriteVcdAnnotation}
import org.scalatest.flatspec.AnyFlatSpec

class TensorMemoryTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "TensorMemory"

  case class Transfer(
                       data: Seq[Int],
                       laneValid: Seq[Boolean],
                       last: Boolean
                     )

  it should "allow progressive addressed reads while the tensor is being written" in {
    val elements = 10
    val parallelism = 4
    val dataWidth = 8

    val transfers = Seq(
      Transfer(
        Seq(0, 1, 2, 3),
        Seq(true, true, true, true),
        last = false
      ),
      Transfer(
        Seq(4, 5, 6, 7),
        Seq(true, true, true, true),
        last = false
      ),
      Transfer(
        Seq(8, 9, 0, 0),
        Seq(true, true, false, false),
        last = true
      )
    )

    test(
      new TensorMemory(
        elements,
        parallelism,
        dataWidth
      )
    ).withAnnotations(
      Seq(
        WriteVcdAnnotation,
        VerilatorBackendAnnotation
      )
    ) { dut =>

      def clearWrite(): Unit = {
        dut.io.write.valid.poke(false.B)
        dut.io.write.bits.last.poke(false.B)

        for (lane <- 0 until parallelism) {
          dut.io.write.bits.data(lane).poke(0.S)
          dut.io.write.bits.laneValid(lane).poke(false.B)
        }
      }

      def pokeWrite(transfer: Transfer): Unit = {
        dut.io.write.valid.poke(true.B)
        dut.io.write.bits.last.poke(transfer.last.B)

        for (lane <- 0 until parallelism) {
          dut.io.write.bits.data(lane).poke(transfer.data(lane).S)
          dut.io.write.bits.laneValid(lane).poke(transfer.laneValid(lane).B)
        }
      }

      def clearRead(): Unit = {
        dut.io.read.request.poke(false.B)
        dut.io.read.release.poke(false.B)

        for (lane <- 0 until parallelism) {
          dut.io.read.address(lane).poke(0.U)
          dut.io.read.enable(lane).poke(false.B)
        }
      }

      def pokeRead(addresses: Seq[Int], enables: Seq[Boolean] = Seq.fill(parallelism)(true)): Unit = {
        require(addresses.length == parallelism)
        require(enables.length == parallelism)

        dut.io.read.request.poke(true.B)

        for (lane <- 0 until parallelism) {
          dut.io.read.address(lane).poke(addresses(lane).U)
          dut.io.read.enable(lane).poke(enables(lane).B)
        }
      }

      def expectRead(expected: Seq[Int]): Unit = {
        require(expected.length == parallelism)
        dut.io.read.dataValid.expect(true.B)

        for (lane <- 0 until parallelism) {
          dut.io.read.data(lane).expect(expected(lane).S)
        }
      }

      dut.io.clear.poke(false.B)
      dut.io.length.foreach(_.poke(elements.U))
      dut.reset.poke(true.B)
      clearWrite()
      clearRead()
      dut.clock.step(2)

      dut.reset.poke(false.B)

      /*
       * Nothing has been written yet.
       *
       * Request elements 0..3. TensorMemory must stall.
       */
      pokeRead(Seq(0, 1, 2, 3))

      dut.io.read.ready.expect(false.B)

      /*
       * Write elements 0..3 while the read request remains active.
       *
       * They are not considered available until the write clock edge.
       */
      pokeWrite(transfers(0))

      dut.io.write.ready.expect(true.B)
      dut.io.read.ready.expect(false.B)

      dut.clock.step()

      /*
       * Elements 0..3 have now crossed the write frontier.
       *
       * The same request can now be accepted.
       */
      dut.io.read.ready.expect(true.B)

      /*
       * Simultaneously write elements 4..7.
       */
      pokeWrite(transfers(1))

      dut.clock.step()

      /*
       * The previously accepted read appears exactly one cycle later.
       */
      clearRead()
      clearWrite()

      expectRead(Seq(0, 1, 2, 3))

      /*
       * Arbitrary independent addresses should work.
       *
       * Elements 0..7 have now been written.
       */
      pokeRead(Seq(7, 2, 5, 0))

      dut.io.read.ready.expect(true.B)

      dut.clock.step()

      clearRead()

      expectRead(Seq(7, 2, 5, 0))

      /*
       * Element 8 and 9 have not arrived yet.
       *
       * Requesting them must stall.
       */
      pokeRead(Seq(6, 7, 8, 9))

      dut.io.read.ready.expect(false.B)

      /*
       * Write final partial TensorTransfer.
       */
      pokeWrite(transfers(2))

      dut.io.write.ready.expect(true.B)

      dut.clock.step()

      /*
       * Elements 8 and 9 are now available.
       */
      dut.io.read.ready.expect(true.B)

      clearWrite()

      dut.clock.step()

      clearRead()

      expectRead(Seq(6, 7, 8, 9))

      /*
       * Disabled lanes do not require valid memory addresses and must
       * produce zero.
       */
      pokeRead(
        addresses = Seq(0, 1, 0, 0),
        enables = Seq(true, true, false, false)
      )

      dut.io.read.ready.expect(true.B)

      dut.clock.step()

      clearRead()

      expectRead(Seq(0, 1, 0, 0))

      /*
       * The producer has completed the tensor, so write.ready stays low
       * until the consumer releases it.
       */
      dut.io.write.ready.expect(false.B)

      dut.io.read.release.poke(true.B)
      dut.clock.step()
      dut.io.read.release.poke(false.B)

      /*
       * TensorMemory has now been recycled and can accept another tensor.
       */
      dut.io.write.ready.expect(true.B)

      /*
       * The write frontier has also returned to zero.
       */
      pokeRead(Seq(0, 1, 2, 3))

      dut.io.read.ready.expect(false.B)
    }
  }
}
