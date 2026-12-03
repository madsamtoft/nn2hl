FIRRTL version 1.2.0
circuit BackendProbe :
  module BackendProbe :
    input clock : Clock
    input reset : UInt<1>
    input io_in : UInt<8> @[src/test/scala/testutil/SimulationBackendSpec.scala 11:14]
    output io_out : UInt<8> @[src/test/scala/testutil/SimulationBackendSpec.scala 11:14]

    reg io_out_REG : UInt<8>, clock with :
      reset => (UInt<1>("h0"), io_out_REG) @[src/test/scala/testutil/SimulationBackendSpec.scala 15:20]
    io_out <= io_out_REG @[src/test/scala/testutil/SimulationBackendSpec.scala 15:10]
    io_out_REG <= mux(reset, UInt<1>("h0"), io_in) @[src/test/scala/testutil/SimulationBackendSpec.scala 15:{20,20,20}]
