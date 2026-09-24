import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import model.NetworkCompiler

class GeneratedNetworkTopTest
    extends AnyFlatSpec
    with ChiselScalatestTester {

  behavior of "GeneratedNetworkTop"

  it should "run tiny_conv end to end" in {

    // --------------------------------------------------
    // Compile the exported model
    // --------------------------------------------------

    val plan =
      NetworkCompiler.compile("tiny_conv_int8")

    require(
      plan.convolutions.nonEmpty,
      "Compiled network contains no convolutions"
    )

    val operation =
      plan.convolutions.head

    println()
    println("========================================")
    println("Compiled network")
    println("========================================")

    println(
      s"Activation memory size: ${plan.activationMemorySize}"
    )

    println(
      s"Weights: ${operation.weights.mkString("[", ", ", "]")}"
    )

    println(
      s"Bias: ${operation.bias}"
    )

    println(
      s"Scale: ${operation.info.requantizationScale}"
    )

    println(
      s"ReLU: ${operation.info.relu}"
    )

    println(
      s"Source bank: ${operation.sourceBank}"
    )

    println(
      s"Destination bank: ${operation.destinationBank}"
    )

    println(
      s"Weight base: ${operation.weightBase}"
    )

    println("========================================")
    println()

    // --------------------------------------------------
    // Start hardware test
    // --------------------------------------------------

    test(new GeneratedNetworkTop(plan)) { dut =>

      // ==================================================
      // INITIALIZE
      // ==================================================

      dut.io.start.poke(false.B)

      /*
       * true means that the external testbench owns
       * the activation memories.
       */
      dut.io.memoryAccess.poke(true.B)

      // Bank 0
      dut.io.memBlock0IO.readEnable.poke(false.B)
      dut.io.memBlock0IO.writeEnable.poke(false.B)

      dut.io.memBlock0IO.readAddress.poke(0.U)
      dut.io.memBlock0IO.writeAddress.poke(0.U)
      dut.io.memBlock0IO.writeData.poke(0.S)

      // Bank 1
      dut.io.memBlock1IO.readEnable.poke(false.B)
      dut.io.memBlock1IO.writeEnable.poke(false.B)

      dut.io.memBlock1IO.readAddress.poke(0.U)
      dut.io.memBlock1IO.writeAddress.poke(0.U)
      dut.io.memBlock1IO.writeData.poke(0.S)

      dut.clock.step()

      // ==================================================
      // INPUT
      // ==================================================

      val input = Seq(
         1,  2,  3,  4,
         5,  6,  7,  8,
         9, 10, 11, 12,
        13, 14, 15, 16
      )

      println("Writing input to Bank 0:")

      input.zipWithIndex.foreach {
        case (value, address) =>

          println(
            s"  address $address <- $value"
          )

          dut.io.memBlock0IO.writeEnable.poke(true.B)
          dut.io.memBlock0IO.writeAddress.poke(address.U)
          dut.io.memBlock0IO.writeData.poke(value.S)

          dut.clock.step()
      }

      dut.io.memBlock0IO.writeEnable.poke(false.B)

      println()
      println("Input preload complete.")
      println()

      // ==================================================
      // START INFERENCE
      // ==================================================

      /*
       * Give activation memory control back to Top.
       *
       * false means TopConvMAC owns the activation banks.
       */
      dut.io.memoryAccess.poke(false.B)

      dut.clock.step()

      println("Starting inference...")

      // One-cycle start pulse.
      dut.io.start.poke(true.B)

      dut.clock.step()

      dut.io.start.poke(false.B)

      // ==================================================
      // WAIT FOR NETWORK
      // ==================================================

      var cycles = 0

      val maxCycles =
        1000

      var producedResults =
        Vector.empty[BigInt]

      while (
        !dut.io.done.peek().litToBoolean &&
        cycles < maxCycles
      ) {

        /*
         * TopConvMAC makes resultValid high during
         * its emit cycle.
         */
        if (
          dut.io.debugResultValid.peek().litToBoolean
        ) {

          val value =
            dut.io.debugResult.peek().litValue

          producedResults =
            producedResults :+ value

          println(
            s"TopConvMAC result " +
              s"${producedResults.length - 1} " +
              s"at cycle $cycles: $value"
          )
        }

        dut.clock.step()

        cycles += 1
      }

      // Check once more after leaving the loop in case
      // a result is visible on the final cycle.
      if (
        dut.io.debugResultValid.peek().litToBoolean
      ) {

        val value =
          dut.io.debugResult.peek().litValue

        producedResults =
          producedResults :+ value

        println(
          s"TopConvMAC result " +
            s"${producedResults.length - 1} " +
            s"at cycle $cycles: $value"
        )
      }

      println()
      println(
        s"Inference ran for $cycles cycles."
      )

      // ==================================================
      // VERIFY COMPLETION
      // ==================================================

      assert(
        cycles < maxCycles,
        s"Network timed out after $maxCycles cycles"
      )

      assert(
        dut.io.done.peek().litToBoolean,
        "Network did not reach DONE"
      )

      println("Network reached DONE.")

      println(
        s"TopConvMAC produced ${producedResults.length} outputs."
      )

      println(
        s"TopConvMAC outputs: " +
          producedResults.mkString("[", ", ", "]")
      )

      /*
       * tiny_conv has output shape:
       *
       * 1 x 3 x 3
       *
       * therefore there should be 9 outputs.
       */
      assert(
        producedResults.length == 9,
        s"Expected 9 TopConvMAC results, " +
          s"but received ${producedResults.length}"
      )

      // ==================================================
      // RETURN MEMORY CONTROL TO TESTBENCH
      // ==================================================

      dut.io.memoryAccess.poke(true.B)

      dut.clock.step()

      // ==================================================
      // READ BANK 1
      // ==================================================

println()
println("Reading Bank 1:")

val result =
  (0 until operation.info.outputElements).map { address =>

    // Issue read request
    dut.io.memBlock1IO.readEnable.poke(true.B)
    dut.io.memBlock1IO.readAddress.poke(address.U)

    dut.clock.step()

    // Remove request
    dut.io.memBlock1IO.readEnable.poke(false.B)

    // The synchronous response should now be valid
    assert(
      dut.io.memBlock1IO.readValid.peek().litToBoolean,
      s"Bank 1 read at address $address did not become valid"
    )

    val value =
      dut.io.memBlock1IO.readData.peek().litValue

    println(
      s"  address $address -> $value"
    )

    value
  }

      // ==================================================
      // PRINT FINAL RESULT
      // ==================================================

      println()
      println("========================================")
      println("Final result")
      println("========================================")

      println(
        result.mkString("[", ", ", "]")
      )

      println("========================================")
      println()

      // ==================================================
      // BASIC CHECKS
      // ==================================================

      assert(
        result.length == operation.info.outputElements,
        s"Expected ${operation.info.outputElements} " +
          s"values, got ${result.length}"
      )

      assert(
        result.exists(_ != 0),
        "All Bank 1 outputs are zero"
      )

      /*
       * At this point both of these should contain
       * the same nine convolution outputs:
       *
       * producedResults:
       *   values directly from TopConvMAC
       *
       * result:
       *   values read back from Bank 1
       */
      assert(
        producedResults == result,
        s"""
           |TopConvMAC outputs and Bank 1 contents differ.
           |
           |TopConvMAC:
           |${producedResults.mkString("[", ", ", "]")}
           |
           |Bank 1:
           |${result.mkString("[", ", ", "]")}
           |""".stripMargin
      )
    }
  }
}