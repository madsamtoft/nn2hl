
#include "verilated.h"
#include <cstdio>
namespace {
const bool record_context_threads = [] {
  auto* file = std::fopen(R"(/home/mads/Projects/nn2hl/build/simulator-regression/context-threads.txt)", "a");
  if (file) {
    std::fprintf(file, "%u\n", Verilated::defaultContextp()->threads());
    std::fclose(file);
  }
  return true;
}();
}
