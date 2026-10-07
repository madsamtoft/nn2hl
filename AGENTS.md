# Project instructions

## Project

This project generates Chisel hardware for neural networks from trained PyTorch models exported to ONNX. The main focus is a reusable hardware generator that supports arbitrary models composed of the implemented operators.

## Structure

- `src/main/scala/...`: Chisel/Scala hardware implementation
- `src/main/resources/...`: BlackBox resources
- `src/test/scala/...`: Chisel/Scala tests
- `training/...`: model training and ONNX export
- `verification/...`: reference generation and verification
- `docs/architecture.md`: architecture and module boundaries
- `docs/testing.md`: test strategy and commands

## Commands

Train NN:  
`make train-onnx MODEL=<model_name>`

Build:  
`make compile-model MODEL=<model_name>`

Module-level tests:  
`make test-operators`

Simple model test:  
`make test-model MODEL=<model_name>`

Full model test:  
`make test-single MODEL=<model_name>`

Full test suite:  
`make test MODEL=all`

## Rules

- Make the smallest change that fully solves the requested task.
- Do not refactor unrelated code.
- Follow existing patterns before introducing new abstractions.
- Run the narrowest relevant tests after changes.
- Run the full suite only when the change warrants it.
- Treat generated artifacts as outputs, not source of truth.

## Context

- Read `docs/architecture.md` when changing architecture or module boundaries.
- Read `docs/testing.md` when adding or changing test infrastructure.