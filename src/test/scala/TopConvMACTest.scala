import chisel3._
import chiseltest._
import model.ConvLayerInfo
import org.scalatest.flatspec.AnyFlatSpec

class TopConvMACTest extends AnyFlatSpec with ChiselScalatestTester {
  it should "convolve a 4x4 image with a 2x2 diagonal kernel" in {
  // Reuse an existing layer as a template.
  val layer = ConvLayerInfo
    .load("config/conv_layers.json")
    .head
    .copy(
      inChannels = 1,
      outChannels = 1,
      pixelX = 4,
      pixelY = 4,
      kernelSize = 2,
      stride = 1,
      padding = 0,
      bias = 0,
      requantizationScale = 1.0,
      relu = false
    )

  // This example must produce a 3x3 output.
  assert(layer.outputHeight == 3)
  assert(layer.outputWidth == 3)

  test(new TopConvMAC(Seq(layer)))
    .withAnnotations(Seq(WriteVcdAnnotation)) { dut =>

      // CHW activation memory: one channel, four rows.
      val activations = Vector(
         1,  2,  3,  4,
         5,  6,  7,  8,
         9, 10, 11, 12,
        13, 14, 15, 16
      )

      // OIHW weight memory: one output channel, one input channel.
      val weights = Vector(
        1, 0,
        0, 1
      )

      // Identity requantization and zero bias:
      //
      //  1 +  6 =  7     2 +  7 =  9     3 +  8 = 11
      //  5 + 10 = 15     6 + 11 = 17     7 + 12 = 19
      //  9 + 14 = 23    10 + 15 = 25    11 + 16 = 27
      val expectedResults = Vector(
         7,  9, 11,
        15, 17, 19,
        23, 25, 27
      )

      // Expected (activation address, weight address) for every tap.
      val expectedRequests = (
        for {
          oy <- 0 until 3
          ox <- 0 until 3
          ky <- 0 until 2
          kx <- 0 until 2
        } yield (
          (oy + ky) * 4 + ox + kx,
          ky * 2 + kx
        )
      ).toVector

      val observedRequests =
        scala.collection.mutable.ArrayBuffer.empty[(Int, Int)]

      val observedResults =
        scala.collection.mutable.ArrayBuffer.empty[Int]

      /*
       * Simulate two one-cycle synchronous read memories.
       *
       * 1. Sample the read requests before the edge.
       * 2. Advance the clock: the MAC consumes the previous responses.
       * 3. Drive the new responses after that edge.
       *
       * Therefore, a request accepted at one edge can be consumed
       * by the MAC at the following edge.
       */
      def memoryClock(): Unit = {
        val activationRead =
          dut.io.activationReadEnable.peek().litToBoolean

        val weightRead =
          dut.io.weightReadEnable.peek().litToBoolean

        assert(
          activationRead == weightRead,
          "Activation and weight reads must occur together"
        )

        val response =
          if (activationRead) {
            val activationAddress =
              dut.io.activationAddress.peek().litValue.toInt

            val weightAddress =
              dut.io.weightAddress.peek().litValue.toInt

            assert(
              activationAddress >= 0 &&
                activationAddress < activations.length,
              s"Invalid activation address: $activationAddress"
            )

            assert(
              weightAddress >= 0 &&
                weightAddress < weights.length,
              s"Invalid weight address: $weightAddress"
            )

            observedRequests += ((activationAddress, weightAddress))

            Some((
              activations(activationAddress),
              weights(weightAddress)
            ))
          } else {
            None
          }

        dut.clock.step()

        response match {
          case Some((activation, weight)) =>
            dut.io.activation.poke(activation.S)
            dut.io.weight.poke(weight.S)

          case None =>
            // No valid response was requested for this cycle.
            dut.io.activation.poke(0.S)
            dut.io.weight.poke(0.S)
        }
      }

      // Initialize inputs and reset.
      dut.io.load.poke(false.B)
      dut.io.start.poke(false.B)
      dut.io.layerIndex.poke(0.U)
      dut.io.bias.poke(0.S)
      dut.io.activation.poke(0.S)
      dut.io.weight.poke(0.S)

      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)

      dut.io.loaded.expect(false.B)
      dut.io.busy.expect(false.B)
      dut.io.finish.expect(false.B)
      dut.io.resultValid.expect(false.B)

      // Load the example configuration.
      dut.io.load.poke(true.B)
      memoryClock()
      dut.io.load.poke(false.B)

      dut.io.loaded.expect(true.B)
      dut.io.inputCount.expect(16.U)
      dut.io.activeInfo.outputHeight.expect(3.U)
      dut.io.activeInfo.outputWidth.expect(3.U)

      assert(observedRequests.isEmpty)

      // Accept start and issue the first memory request.
      dut.io.start.poke(true.B)

      dut.io.activationReadEnable.expect(true.B)
      dut.io.activationAddress.expect(0.U)
      dut.io.weightReadEnable.expect(true.B)
      dut.io.weightAddress.expect(0.U)

      memoryClock()
      dut.io.start.poke(false.B)

      // We are now in the first accumulation cycle.
      // Each output uses four accumulation cycles and one emit cycle.
      var cycles = 0
      val timeout = 60

      while (
        !dut.io.finish.peek().litToBoolean &&
        cycles < timeout
      ) {
        dut.io.busy.expect(true.B)

        val shouldEmit = cycles % 5 == 4
        dut.io.resultValid.expect(shouldEmit.B)

        if (shouldEmit) {
          val outputIndex = observedResults.length

          assert(
            outputIndex < expectedResults.length,
            "Received too many outputs"
          )

          dut.io.result.expect(expectedResults(outputIndex).S)

          observedResults += dut.io.result.peek().litValue.toInt
        }

        memoryClock()
        cycles += 1
      }

      // Nine outputs, each taking four accumulation cycles plus one emit.
      assert(cycles == 45, s"Expected 45 cycles after start, got $cycles")

      assert(
        observedResults.toVector == expectedResults,
        s"Unexpected results: ${observedResults.mkString(", ")}"
      )

      // Verify every memory address, including rereads between windows.
      assert(
        observedRequests.toVector == expectedRequests,
        "Memory request sequence did not match the kernel traversal"
      )

      assert(observedRequests.length == 36)

      dut.io.finish.expect(true.B)
      dut.io.busy.expect(false.B)
      dut.io.resultValid.expect(false.B)
      dut.io.activationReadEnable.expect(false.B)
      dut.io.weightReadEnable.expect(false.B)

      // Finish must be a one-cycle pulse.
      memoryClock()

      dut.io.finish.expect(false.B)
      dut.io.busy.expect(false.B)
      dut.io.resultValid.expect(false.B)
    }
}
 

  it should "convolve a 4x4 picture with two output channels and a VCD" in {
    val layer = ConvLayerInfo("conv0", 1, 2, 4, 4, 2)
    val activations = Vector(
       1,  2,  3,  4,
       5,  6,  7,  8,
       9, 10, 11, 12,
      13, 14, 15, 16
    )
    val kernel = Vector(1, 0, 1, 0)
    val weights = kernel ++ kernel
    val oneChannelExpected = Vector(6, 8, 10, 14, 16, 18, 22, 24, 26)
    val expectedResults = oneChannelExpected ++ oneChannelExpected

    test(new TopConvMAC(Seq(layer))).withAnnotations(Seq(WriteVcdAnnotation)) { dut =>
      def memoryClock(): Unit = {
        val activationRead = dut.io.activationReadEnable.peek().litToBoolean
        val weightRead = dut.io.weightReadEnable.peek().litToBoolean
        assert(activationRead == weightRead, "Activation and weight reads must occur together")

        val response =
          if (activationRead) {
            val activationAddress = dut.io.activationAddress.peek().litValue.toInt
            val weightAddress = dut.io.weightAddress.peek().litValue.toInt
            require(activationAddress >= 0 && activationAddress < activations.length,
              s"Invalid activation address: $activationAddress")
            require(weightAddress >= 0 && weightAddress < weights.length,
              s"Invalid weight address: $weightAddress")
            Some((activations(activationAddress), weights(weightAddress)))
          } else {
            None
          }

        dut.clock.step()

        response match {
          case Some((activation, weight)) =>
            dut.io.activation.poke(activation.S)
            dut.io.weight.poke(weight.S)
          case None =>
            dut.io.activation.poke(0.S)
            dut.io.weight.poke(0.S)
        }
      }

      dut.io.load.poke(false.B)
      dut.io.start.poke(false.B)
      dut.io.layerIndex.poke(0.U)
      dut.io.bias.poke(0.S)
      dut.io.activation.poke(0.S)
      dut.io.weight.poke(0.S)

      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)

      dut.io.load.poke(true.B)
      memoryClock()
      dut.io.load.poke(false.B)
      dut.io.loaded.expect(true.B)

      dut.io.start.poke(true.B)
      dut.io.activationReadEnable.expect(true.B)
      dut.io.activationAddress.expect(0.U)
      dut.io.weightReadEnable.expect(true.B)
      dut.io.weightAddress.expect(0.U)
      memoryClock()
      dut.io.start.poke(false.B)

      var resultIndex = 0
      var cycles = 0
      while (!dut.io.finish.peek().litToBoolean && cycles < 120) {
        if (dut.io.resultValid.peek().litToBoolean) {
          assert(resultIndex < expectedResults.length, "Received too many outputs")
          dut.io.result.expect(expectedResults(resultIndex).S)
          resultIndex += 1
        }
        memoryClock()
        cycles += 1
      }

      assert(cycles < 120, "TopConvMAC did not finish")
      assert(resultIndex == expectedResults.length,
        s"Expected \${expectedResults.length} outputs, got $resultIndex")
      dut.io.finish.expect(true.B)
      dut.io.busy.expect(false.B)
      dut.io.resultValid.expect(false.B)

      memoryClock()
      dut.io.finish.expect(false.B)
    }
  }
}
