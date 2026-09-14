package operators

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  // Include a single output, rectangular image, stride, padding, and singleton axes.
  for ((h, w, k, s, p) <- Seq((3,3,3,1,0), (3,4,2,1,0), (4,5,3,2,1),
                             (1,1,1,1,0), (1,2,3,1,2))) {
    it should s"compute and handshake for $h x $w, kernel $k, stride $s, padding $p" in {
      test(new ConvMAC(h, w, k, s, p)).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
        val oh = (h + 2*p - k)/s + 1
        val ow = (w + 2*p - k)/s + 1
        val cycles = oh * ow * (k*k + 2)
        def wrap(x: BigInt): BigInt = {
          val bits = BigInt(1) << 32
          ((x + (bits >> 1)) % bits + bits) % bits - (bits >> 1)
        }
        dut.io.start.poke(false.B)
        dut.io.bias.poke(0.S)
        for (y <- 0 until h; x <- 0 until w) dut.io.in(y)(x).poke(0.S)
        for (y <- 0 until k; x <- 0 until k) dut.io.weights(y)(x).poke(0.S)
        dut.clock.step(2)
        dut.io.busy.expect(false.B)
        dut.io.done.expect(false.B)

        for (run <- 0 until 3) {
          val input = Array.tabulate(h,w)((y,x) => if(run == 2) -128 else (y*w+x+1)*(if(run == 0) 1 else -1))
          val weights = Array.tabulate(k,k)((y,x) => if(run == 2) -128 else if((y*k+x)%2 == 0) 1 else 0)
          val bias = if(run == 2) BigInt(Int.MaxValue) else BigInt(2)
          for (y <- 0 until h; x <- 0 until w) dut.io.in(y)(x).poke(input(y)(x).S)
          for (y <- 0 until k; x <- 0 until k) dut.io.weights(y)(x).poke(weights(y)(x).S)
          dut.io.bias.poke(bias.S)
          dut.io.start.poke(true.B)
          dut.clock.step()
          dut.io.start.poke(false.B)
          for (cycle <- 0 until cycles) {
            dut.io.busy.expect(true.B)
            dut.io.done.expect(false.B)
            // An extra start while busy must not restart the computation.
            dut.io.start.poke((cycle == 1).B)
            dut.clock.step()
          }
          dut.io.start.poke(false.B)
          dut.io.done.expect(true.B)
          dut.io.busy.expect(false.B)
          for (y <- 0 until oh; x <- 0 until ow) {
            val products = for (ky <- 0 until k; kx <- 0 until k) yield {
              val iy = y*s+ky-p
              val ix = x*s+kx-p
              if(iy >= 0 && iy < h && ix >= 0 && ix < w)
                BigInt(input(iy)(ix)) * weights(ky)(kx) else BigInt(0)
            }
            dut.io.out(y)(x).expect(wrap(bias + products.sum).S)
          }
          val saved = dut.io.out.peek()
          dut.clock.step(3)
          dut.io.done.expect(false.B)
          dut.io.busy.expect(false.B)
          dut.io.out.expect(saved)
        }
        // Reset during a computation aborts it and clears the output registers.
        dut.io.start.poke(true.B)
        dut.clock.step()
        dut.io.start.poke(false.B)
        dut.clock.step(2)
        dut.reset.poke(true.B)
        dut.clock.step()
        dut.reset.poke(false.B)
        dut.io.busy.expect(false.B)
        dut.io.done.expect(false.B)
        for (y <- 0 until oh; x <- 0 until ow) dut.io.out(y)(x).expect(0.S)
      }
    }
  }
}
