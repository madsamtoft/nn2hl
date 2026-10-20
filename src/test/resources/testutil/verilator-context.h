#ifndef NN2HL_VERILATOR_CONTEXT_H
#define NN2HL_VERILATOR_CONTEXT_H

#include "verilated.h"

// ChiselTest 0.6.2 loads a separate library for each simulation. On macOS,
// closing those libraries leaves Verilator's default-context worker pools alive.
// Our models are single-threaded: prevent unused workers before model creation.
namespace {
struct Nn2hlVerilatorContext {
    Nn2hlVerilatorContext() { Verilated::defaultContextp()->threads(1); }
};
const Nn2hlVerilatorContext nn2hl_verilator_context;
}

#endif
