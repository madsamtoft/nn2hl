# Python test failure investigation — 2026-10-18

> Archived evidence. Statements, commands and source paths below describe the
> recorded revision and setup, including retired components. They are not current
> operating instructions. See [current guides](../README.md) and the
> [archive index](README.md) for scope and local-artifact availability.

The two failures recorded in [the architecture audit](architecture-audit.md)
reproduce before this repair: **93/95 passed**, across 12 discovered modules.
Both originate in outdated Make command expectations. After repair,
**95/95 pass**, with no skips or expected failures. Numerical expectations,
production Python/Scala code, and existing model artifacts are unchanged.

## Environment and reproduction

Commands ran from `/Users/mads/Desktop/Git/nn2hl` using bash, at HEAD
`c38794d98f9e651cc0e38df8aa1ee67001e73b51` plus the existing architecture/clock
working-tree changes. Those changes were retained, including the existing
clock-profile test in `tests/test_makefile.py`.

| Component | Observed value |
| --- | --- |
| Interpreter | `/Users/mads/.pyenv/versions/3.13.12/bin/python3` (through the pyenv `python3` shim) |
| Python | 3.13.12, Clang 17.0.0 |
| Platform | macOS 26.5.2, arm64 |
| Environment | pyenv base environment; no repository `.venv` |
| GNU Make | `/usr/bin/make`, 3.81 |
| NumPy | 2.3.4 |
| ONNX | 1.22.0 |
| ONNX Runtime | 1.29.0, CPU oracle |
| ONNX Script | 0.7.1 |
| PyTorch / torchvision | 2.13.0 / 0.28.0 |
| PyYAML / pyserial | 6.0.3 / 3.5 |

The numerical/training versions match `ci/requirements.txt` and
`ci/training-requirements.txt`. `python3 -m pip check` reports
`No broken requirements found.` No dependencies were installed or changed.
Hosted CI specifies Ubuntu 24.04/Python 3.12; that platform was not run here.

Exact reproduction and validation commands (all from the repository root):

```bash
python3 -V
python3 -m pip check
python3 -m pip freeze
make --version
python3 -B -m unittest discover -s tests -p test_makefile.py -v
python3 -B -m ci.run_python
```

| Test command | Before repair | After repair |
| --- | --- | --- |
| Makefile selection above | 7/9 pass, two failures, exit 1 | 9/9 pass, exit 0 |
| Full `ci.run_python` selection above | 93/95 pass, same two failures, exit 1 | 95/95 pass, exit 0 |

Environment isolation was also checked after repair with this exact command;
all nine tests pass (exit 0):

```bash
env MODEL=gan DATASET=external_dataset BATCH_SIZE=11 EPOCHS=13 LEARNING_RATE=0.125 DEVICE=auto ONNX_FILES=external.onnx python3 -B -m unittest discover -s tests -p test_makefile.py -v
```

Full local run logs, interpreter details and `pip freeze` were retained in
`/tmp/nn2hl-python-investigation/` (`environment.txt`, `pip-freeze.txt`,
`makefile-baseline.log`, `suite-baseline.log`, `makefile-fixed.log`,
`suite-fixed.log`, `makefile-inherited-settings.log`). The baseline Makefile log
is copied verbatim below so the failure evidence survives temporary-file cleanup.

## Failure classification and repair

| Test | Actual command difference | Cause |
| --- | --- | --- |
| `test_parallel_preparation_waits_for_training_and_forwards_settings` | Actual training argv contains `--device cpu` between `--epochs 2` and `--learning-rate 0.005`; expected argv omits it | Outdated test expectation |
| `test_standalone_training_and_cli_forwarding`, `('train', 'MODEL=mlp')` subtest | Both recorded start/finish events contain `--device cpu`; expected events omit it | Same outdated expectation |

This diagnosis follows the production contract independently of the passing
hardware baseline: `config.mk` defines `DEVICE ?= cpu`, `training/Makefile`
explicitly forwards `--device $(DEVICE)`, and `training.train.parse_args`
accepts `auto/cpu/cuda` with default `cpu`. Commit `809ab0a` added the Make
device default and forwarding before the architecture cleanup. The existing
training device-selection test exercises CPU, automatic CUDA selection and
unavailable-CUDA rejection. The failing Make tests run a command recorder,
not PyTorch, so neither failure involves tensor computations or hardware.

The repair adds `--device cpu` to both exact expected argument lists. Full
argv/event equality, ordering, failure propagation and working-directory
assertions remain. The existing precedence test now checks an environment
`DEVICE=cuda` and a command-line `DEVICE=cpu` override through root training,
standalone training and parallel `train-onnx`; the recorder requires no GPU.
The fixture clears inherited training settings before applying deliberate
environment overrides, keeping default-value checks independent of shell
configuration. The training documentation's stale `auto` default is corrected
to `cpu`.

There is no evidence here of an implementation regression, incompatible or
missing dependency, stale artifact, path failure, random/numerical failure or
Python-version-induced mismatch. The inherited-settings issue is a fixture
robustness improvement, not the cause of the original two failures. The
baseline ONNX Runtime telemetry warning (in-memory identifier after failing
to persist a device ID) and pip cache-permission warnings did not prevent
imports, numerical execution or dependency validation.

## Pipeline review and verification limits

The full supported suite is `ci.run_python`: standard-library unittest
discovery over `tests/` and `verification/`, with empty modules, skips and
expected failures rejected. The 95 passing cases include:

- Synthetic QAT training, parameter updates and finite values; GAN checkpoint
  restoration, generator-only inference export, QDQ presence and ONNX validation.
- Manifest selection/rejection, explicit-path and compatibility entry points,
  extraction paths and batch validation, and repeatable synthetic fixtures.
- Integer/ONNX reference-source separation, seeded byte-exact serialization,
  post-Flatten quantization conversions and interrupted-generation handling.
- Exact quantization comparisons over signed INT8 values, ties, nonzero zero
  points, saturation, non-binary scale ratios and ordered intermediate rounding.
- Provenance rejection of changed models/parameters, modified or missing
  vectors, stale/aliased indices, malformed manifests, precision/source changes
  and attempts to bypass incomplete v2 data through legacy compatibility.
- Exact reviewed Softmax output arrays and rejection of changes at every
  output position, preserving the established approximation boundary.

Source inspection covered QAT/export, quantized weight/INT32 bias extraction,
integer reference handlers and I/O, the ONNX oracle, provenance checks and the
Chisel Requantize/Softmax construction. Runtime requantization retains signed
ties-to-even division, zero-point handling and INT8 saturation. No precision,
scale, zero point, accumulator or expected tensor was changed.

The known differences documented in [verification](../testing.md) remain:
NumPy/Scala constant-construction tie rules, quantized INT32 bias approximation,
Tanh quantization and the rounded Softmax reciprocal. These are separate from
the reproduced failures. Passing this suite does not prove universal ONNX or
hardware equivalence, arbitrary asymmetric-model support, CUDA QAT execution,
or compatibility with every dependency version. No trained-model regeneration,
Scala simulation, RTL generation or FPGA build was needed for this test/doc-only
repair; the earlier hardware baseline was not rerun.

## Original focused-run output

```text
test_clock_profile_forwards_frequency_and_keeps_legacy_generation (test_makefile.MakefileTest.test_clock_profile_forwards_frequency_and_keeps_legacy_generation) ... ok
test_dependency_installation_is_explicit (test_makefile.MakefileTest.test_dependency_installation_is_explicit) ... ok
test_environment_defaults_and_command_line_precedence (test_makefile.MakefileTest.test_environment_defaults_and_command_line_precedence) ... ok
test_help_does_not_run_python (test_makefile.MakefileTest.test_help_does_not_run_python) ... ok
test_parallel_preparation_waits_for_training_and_forwards_settings (test_makefile.MakefileTest.test_parallel_preparation_waits_for_training_and_forwards_settings) ... FAIL
test_preparation_propagates_failures_and_stops_after_failed_training (test_makefile.MakefileTest.test_preparation_propagates_failures_and_stops_after_failed_training) ... ok
test_standalone_training_and_cli_forwarding (test_makefile.MakefileTest.test_standalone_training_and_cli_forwarding) ... 
  test_standalone_training_and_cli_forwarding (test_makefile.MakefileTest.test_standalone_training_and_cli_forwarding) (arguments=('train', 'MODEL=mlp')) ... FAIL
test_subdirectory_defaults_and_root_relative_python (test_makefile.MakefileTest.test_subdirectory_defaults_and_root_relative_python) ... ok
test_verification_only_does_not_train_or_extract (test_makefile.MakefileTest.test_verification_only_does_not_train_or_extract) ... ok

======================================================================
FAIL: test_parallel_preparation_waits_for_training_and_forwards_settings (test_makefile.MakefileTest.test_parallel_preparation_waits_for_training_and_forwards_settings)
----------------------------------------------------------------------
Traceback (most recent call last):
  File "/Users/mads/Desktop/Git/nn2hl/tests/test_makefile.py", line 88, in test_parallel_preparation_waits_for_training_and_forwards_settings
    self.assertEqual(records[0]['args'], [
    ~~~~~~~~~~~~~~~~^^^^^^^^^^^^^^^^^^^^^^
        '-m', 'training.train', '--model', 'gan', '--dataset', 'mnist',
        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
        '--batch-size', '7', '--epochs', '2', '--learning-rate', '0.005',
        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
    ])
    ^^
AssertionError: Lists differ: ['-m'[81 chars]'--epochs', '2', '--device', 'cpu', '--learning-rate', '0.005'] != ['-m'[81 chars]'--epochs', '2', '--learning-rate', '0.005']

First differing element 10:
'--device'
'--learning-rate'

First list contains 2 additional elements.
First extra element 12:
'--learning-rate'

  ['-m',
   'training.train',
   '--model',
   'gan',
   '--dataset',
   'mnist',
   '--batch-size',
   '7',
   '--epochs',
   '2',
-  '--device',
-  'cpu',
   '--learning-rate',
   '0.005']

======================================================================
FAIL: test_standalone_training_and_cli_forwarding (test_makefile.MakefileTest.test_standalone_training_and_cli_forwarding) (arguments=('train', 'MODEL=mlp'))
----------------------------------------------------------------------
Traceback (most recent call last):
  File "/Users/mads/Desktop/Git/nn2hl/tests/test_makefile.py", line 195, in test_standalone_training_and_cli_forwarding
    self.assertEqual(self.records(), [
    ~~~~~~~~~~~~~~~~^^^^^^^^^^^^^^^^^^
        {'event': 'start', 'args': expected, 'cwd': str(self.directory.resolve())},
        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
        {'event': 'finish', 'args': expected, 'cwd': str(self.directory.resolve())},
        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
    ])
    ^^
AssertionError: Lists differ: [{'ev[125 chars], '--device', 'cpu', '--learning-rate', '1e-3'[336 chars]wx'}] != [{'ev[125 chars], '--learning-rate', '1e-3'], 'cwd': '/private[298 chars]wx'}]

First differing element 0:
{'eve[124 chars], '--device', 'cpu', '--learning-rate', '1e-3'[76 chars]iwx'}
{'eve[124 chars], '--learning-rate', '1e-3'], 'cwd': '/private[57 chars]iwx'}

Diff is 877 characters long. Set self.maxDiff to None to see it.

----------------------------------------------------------------------
Ran 9 tests in 1.786s

FAILED (failures=2)
```
