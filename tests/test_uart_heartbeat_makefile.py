import json
import os
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


@unittest.skipUnless(shutil.which("make"), "GNU Make is required")
class HeartbeatMakeTest(unittest.TestCase):
    def test_heartbeat_elaborates_only_diagnostic_then_builds_with_isolated_inputs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "vivado").mkdir()
            for name in ("Makefile", "config.mk", "vivado/targets.mk"):
                shutil.copy2(ROOT / name, root / name)
            stub = root / "record.py"
            stub.write_text("import json,sys\nfrom pathlib import Path\n"
                            "with Path('calls.jsonl').open('a') as f: f.write(json.dumps(sys.argv[1:])+'\\n')\n")
            command = shlex.join([sys.executable, str(stub)])
            env = {k: v for k, v in os.environ.items() if k not in ("MAKEFLAGS", "MFLAGS", "GNUMAKEFLAGS")}
            result = subprocess.run(["make", "fpga-uart-heartbeat", f"SBT={command} sbt",
                                     f"MAKE={command} make", "FPGA_HEARTBEAT_RTL_DIR=saved/rtl",
                                     "FPGA_HEARTBEAT_BUILD_ROOT=saved/build"],
                                    cwd=root, env=env, capture_output=True, text=True, timeout=20)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            calls = [json.loads(line) for line in (root / "calls.jsonl").read_text().splitlines()]
            self.assertEqual(calls[0], ["sbt", "runMain top.UartHeartbeatTop saved/rtl"])
            self.assertEqual(calls[1][:4], ["make", "-f", "vivado/Makefile", "build"])
            for arg in ("FPGA_TOP=UartHeartbeatTop", "FPGA_PROJECT=uart_heartbeat",
                        "FPGA_PART=xc7a200tfbv484-2", "FPGA_RTL_DIR=saved/rtl",
                        "FPGA_BUILD_ROOT=saved/build", "FPGA_PARAMETER_DIR=", "FPGA_WRAPPER_DIR=",
                        "FPGA_XDC_DIR=vivado/boards/shengteng_pro", "FPGA_CLOCK_PERIOD_NS=20.0",
                        "FPGA_MESSAGE_DIR=saved/build/messages"):
                self.assertIn(arg, calls[1])
            self.assertEqual(len(calls), 2)
