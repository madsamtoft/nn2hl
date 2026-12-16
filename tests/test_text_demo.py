import csv
from pathlib import Path
from types import SimpleNamespace
import tempfile
import unittest
from unittest.mock import patch

import numpy as np
from sklearn.preprocessing import StandardScaler

from demonstration import text_demo as demo
from training.sms_spam import encode_sms


class TextDemoTest(unittest.TestCase):
    def test_retry_preserves_incomplete_uart_run(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with patch.object(demo, "Path", return_value=root):
                first = demo.create_run_directory("sms_cnn_int8", "mock", None)
                (first / "results.csv").touch()
                retry = demo.create_run_directory("sms_cnn_int8", "mock", None)
                offline = demo.create_run_directory("sms_cnn_int8", None, None)
            self.assertEqual(first.name, "uart")
            self.assertEqual(retry.name, "uart-002")
            self.assertEqual(offline.name, "reference")
            self.assertEqual((first / "results.csv").read_bytes(), b"")

    def test_sms_uses_training_encoder_and_signed_argmax(self):
        message = "é" + "A" * 160
        with patch("sys.stderr"):
            labeled, plain = list(demo.sms_samples(["spam\t" + message, "Hello"]))
        self.assertEqual(labeled[0]["intended"], "spam")
        self.assertEqual(plain[0]["intended"], "")
        np.testing.assert_array_equal(labeled[1][0], encode_sms(message).numpy())
        self.assertEqual(demo.decode("sms_cnn_int8", b"\x80\x01", {})["class"], "spam")
        with self.assertRaises(ValueError):
            list(demo.sms_samples(["invalid\tHello"]))

    def test_housing_uses_whole_dataset_and_dollar_units(self):
        data = np.arange(32, dtype=float).reshape(4, 8)
        dataset = SimpleNamespace(data=data, target=[1, 2, 3, 4], feature_names=list("abcdefgh"))
        with patch.object(demo, "fetch_california_housing", return_value=dataset) as fetch:
            indexed, manual = list(demo.housing_samples(["1", "8,9,10,11,12,13,14,15"], "cache"))
            fetch.assert_called_once_with(data_home="cache", download_if_missing=False)
            for invalid in ["4", "1 2", "nan 1 2 3 4 5 6 7"]:
                with self.assertRaises(ValueError):
                    list(demo.housing_samples([invalid], "cache"))
        self.assertEqual(indexed[0]["target_usd"], 200000)
        self.assertEqual(manual[0]["target_usd"], "")
        np.testing.assert_array_equal(indexed[1], StandardScaler().fit_transform(data)[1:2].astype(np.float32))
        np.testing.assert_array_equal(indexed[1], manual[1])
        result = demo.decode("housing_mlp_int8", b"\xff", {"scale": .25, "zero_point": -5})
        self.assertEqual(result["estimate_usd"], 100000)

    def test_mismatch_preserves_actual_output_and_fails(self):
        q = {"type": "int8", "scale": .25, "zero_point": 0}
        meta = {"inputs": [{"name": "x", "shape": [1, 128, 1, 160]}],
                "outputs": [{"tensor": "y", "shape": [1, 2]}], "quantization": {"x": q, "y": q}}

        def send(command, check):
            self.assertTrue(check)
            Path(command[command.index("--output") + 1]).write_text("FF\n01\n")

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            args = SimpleNamespace(model="sms_cnn_int8", input=root / "input.txt",
                                   output=root / "run", port="mock", baud=115200)
            args.input.write_text("ham\tHello\n")
            with patch.object(demo, "load_model_json", return_value=meta), \
                    patch.object(demo, "load_parameters", return_value={}), \
                    patch.object(demo, "generate_node_references", return_value={"y": np.array([1, -1], np.int8)}), \
                    patch.object(demo.subprocess, "run", side_effect=send), patch("builtins.print"):
                with self.assertRaisesRegex(SystemExit, "differs"):
                    demo.run(args)
                with self.assertRaises(FileExistsError):
                    demo.run(args)
            with (args.output / "results.csv").open() as report:
                row = next(csv.DictReader(report))
            self.assertEqual((row["reference_class"], row["fpga_class"], row["exact_match"]),
                             ("ham", "spam", "False"))
