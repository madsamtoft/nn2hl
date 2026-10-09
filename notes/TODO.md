# Historical task list

This working list predates the current loader, memory interfaces, randomized tests, and CI. Entries are preserved as historical planning, not a statement of missing functionality. Check [architecture](../docs/architecture.md), [testing](../docs/testing.md), and source before starting work.

# High
- Parse post-onnx .json and HEX format in chisel, and create valid data types
# Medium
- Implement Randomized testing
- Continiuous integration
- Memory & Interface implementation
- Are we producing ready/valid each clock cycle
# Low
- Evaluate NN in pytorch, onnx and hardware
- MAC multiplcation accumalter module for scaling multiplying uses
- Small rounding error in ReQuantization
- Add active registers in each module to debug for bubbles