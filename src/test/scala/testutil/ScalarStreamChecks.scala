package testutil

import chisel3._
import chiseltest._
import interfaces.TensorStreamPort
import testutil.TestUtils.{expectTensorTransfer, pokeTensorTransfer}

/** Additional backpressure checks for the scalar combinational stream operators. */
object ScalarStreamChecks {
  def heldTransfers(clock: Clock, input: TensorStreamPort, output: TensorStreamPort,
                    values: Seq[BigInt], expected: Seq[BigInt], clue: String): Unit = {
    require(input.bits.data.length == 1 && output.bits.data.length == 1)
    require(values.nonEmpty && values.size == expected.size)
    for (packet <- values.indices) {
      pokeTensorTransfer(input, values, packet)
      input.valid.poke(true.B)
      output.ready.poke(false.B)
      // Check every held cycle, including the final tensor packet, before acceptance.
      for (_ <- 0 until 3) {
        input.ready.expect(false.B, clue)
        output.valid.expect(true.B, clue)
        expectTensorTransfer(output, expected, packet, clue)
        clock.step()
      }
      output.ready.poke(true.B)
      input.ready.expect(true.B, clue)
      output.valid.expect(true.B, clue)
      expectTensorTransfer(output, expected, packet, clue)
      clock.step()
    }
    input.valid.poke(false.B)
    output.ready.poke(false.B)
  }
}
