package operators.common

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class DivideRoundEvenSpec extends AnyFlatSpec with ChiselScalatestTester {
  behavior of "DivideRoundEven"

  private def rounded(n: BigInt, d: BigInt): BigInt = {
    val (q, r) = n /% d
    q + (if (2 * r > d || (2 * r == d && q.testBit(0))) 1 else 0)
  }

  for ((nw, dw, qw) <- Seq((1, 1, 1), (8, 5, 8), (7, 9, 8), (33, 30, 8))) {
    it should s"preserve exact rounding, latency and restart at widths $nw/$dw/$qw" in {
      val rng = new scala.util.Random(42)
      val nmax = (BigInt(1) << nw) - 1
      val dmax = (BigInt(1) << dw) - 1
      val cases = if (nw <= 8 && dw <= 5) {
        for (n <- BigInt(0) to nmax; d <- BigInt(1) to dmax) yield (n, d)
      } else {
        val divisors = Seq(BigInt(1), BigInt(2), BigInt(3), BigInt(10), dmax, dmax - 1)
        val boundaries = for {
          d <- divisors
          q <- Seq(0, 1, 2, 3, 126, 127, 254)
          r <- Seq(BigInt(0), (d - 1) / 2, d / 2, d / 2 + 1, d - 1)
          n = q * d + r if n <= nmax && r < d
        } yield (n, d)
        val random = Seq.fill(300) {
          val n = BigInt(nw, rng)
          val minD = (n / 255 + 1).max(BigInt(1))
          val d = minD + BigInt(dw, rng) % (dmax - minD + 1)
          (n, d)
        }
        (boundaries ++ random).distinct
      }
      test(new DivideRoundEven(nw, dw, qw))
        .withAnnotations(testutil.SimulationBackend.select(Seq(VerilatorBackendAnnotation))) { dut =>
          dut.clock.setTimeout(0)
          dut.io.start.poke(false.B)
          dut.io.numerator.poke(0.U)
          dut.io.denominator.poke(1.U)
          dut.clock.step()
          for (((n, d), index) <- cases.zipWithIndex) {
            dut.io.busy.expect(false.B)
            dut.io.start.poke(true.B)
            dut.io.numerator.poke(n.U)
            dut.io.denominator.poke(d.U)
            dut.clock.step()
            for (step <- 0 until nw) {
              dut.io.busy.expect(true.B)
              dut.io.valid.expect(false.B)
              // A start while busy must not replace the accepted operands.
              dut.io.start.poke((index % 7 == 0 && step == 0).B)
              dut.io.numerator.poke(0.U)
              dut.io.denominator.poke(1.U)
              dut.clock.step()
            }
            dut.io.busy.expect(false.B)
            dut.io.valid.expect(true.B)
            dut.io.result.expect(rounded(n, d).U)
            dut.io.start.poke(false.B)
            dut.clock.step()
            dut.io.valid.expect(false.B)
            dut.io.result.expect(rounded(n, d).U)
          }
          dut.io.start.poke(true.B)
          dut.clock.step()
          dut.io.start.poke(false.B)
          dut.reset.poke(true.B)
          dut.clock.step()
          dut.reset.poke(false.B)
          dut.io.busy.expect(false.B)
          dut.io.valid.expect(false.B)
          dut.io.result.expect(0.U)
          dut.clock.step(nw + 1)
          dut.io.valid.expect(false.B)
          info(s"Checked ${cases.size} exact quotients at widths $nw/$dw/$qw")
        }
    }
  }
}
