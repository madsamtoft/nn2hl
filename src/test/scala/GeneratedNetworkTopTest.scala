it should "run tiny_conv end to end" in {

  val plan =
    NetworkCompiler.compile("tiny_conv_int8")

  test(new GeneratedNetworkTop(plan)) { dut =>

    // -------------------------------
    // INITIALIZE
    // -------------------------------

    dut.io.start.poke(false.B)
    dut.io.memoryAccess.poke(true.B)

    dut.io.memBlock0IO.readEnable.poke(false.B)
    dut.io.memBlock0IO.writeEnable.poke(false.B)

    dut.io.memBlock1IO.readEnable.poke(false.B)
    dut.io.memBlock1IO.writeEnable.poke(false.B)

    dut.clock.step()

    // -------------------------------
    // PRELOAD INPUT
    // -------------------------------

    val input = Seq(
       1,  2,  3,  4,
       5,  6,  7,  8,
       9, 10, 11, 12,
      13, 14, 15, 16
    )

    input.zipWithIndex.foreach {
      case (value, address) =>

        dut.io.memBlock0IO.writeEnable.poke(true.B)
        dut.io.memBlock0IO.writeAddress.poke(address.U)
        dut.io.memBlock0IO.writeData.poke(value.S)

        dut.clock.step()
    }

    dut.io.memBlock0IO.writeEnable.poke(false.B)

    // -------------------------------
    // START INFERENCE
    // -------------------------------

    dut.io.memoryAccess.poke(false.B)

    dut.io.start.poke(true.B)
    dut.clock.step()

    dut.io.start.poke(false.B)

    // -------------------------------
    // WAIT
    // -------------------------------

    var cycles = 0
    val maxCycles = 1000

    while (
      !dut.io.done.peek().litToBoolean &&
      cycles < maxCycles
    ) {
      dut.clock.step()
      cycles += 1
    }

    assert(
      dut.io.done.peek().litToBoolean,
      "Network did not finish"
    )

    // -------------------------------
    // READ OUTPUT
    // -------------------------------

    dut.io.memoryAccess.poke(true.B)
    dut.clock.step()

    val result =
      (0 until 9).map { address =>

        dut.io.memBlock1IO.readEnable.poke(true.B)
        dut.io.memBlock1IO.readAddress.poke(address.U)

        dut.clock.step()

        dut.io.memBlock1IO.readEnable.poke(false.B)

        dut.clock.step()

        dut.io.memBlock1IO.readData.peek().litValue
      }

    println(
      s"Result: ${result.mkString("[", ", ", "]")}"
    )

    assert(result.length == 9)
  }
}