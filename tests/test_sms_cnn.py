import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

import torch

from extract.pipeline import extract_paths
from training import train
from training.datasets import get_dataset
from training.extract import resolve_exports
from training.models import get_model
from training.sms_spam import encode_sms
from training.tasks.standard import get_criterion


class SMSClassificationTest(unittest.TestCase):
    def test_encoding(self):
        empty = encode_sms("")
        self.assertEqual(empty.shape, (128, 1, 160))
        self.assertEqual(empty.dtype, torch.float32)
        self.assertEqual(empty.count_nonzero(), 0)
        expected = torch.zeros_like(empty)
        for i, char in enumerate("A?\x00"):
            expected[ord(char), 0, i] = 1
        torch.testing.assert_close(encode_sms("A🙂\x00"), expected)
        full = encode_sms("b" * 160 + "z")
        self.assertEqual(full.sum(), 160)
        self.assertTrue(full[ord("b")].eq(1).all())

    def test_download_parse_and_reuse_cache(self):
        archive = io.BytesIO()
        with ZipFile(archive, "w") as data:
            data.writestr("SMSSpamCollection", "ham\t\r\nspam\tcafé\t! \n")
        archive.seek(0)
        with tempfile.TemporaryDirectory() as tmp, patch(
            "training.sms_spam.urlopen", return_value=archive
        ) as download:
            dataset, example = get_dataset("sms_spam", Path(tmp))
            cached, _ = get_dataset("sms_spam", Path(tmp))
            download.assert_called_once()
            self.assertEqual(len(dataset), 2)
            self.assertEqual(example.shape, (1, 128, 1, 160))
            for i, message in enumerate(("", "café\t! ")):
                sample, label = cached[i]
                torch.testing.assert_close(sample, encode_sms(message))
                self.assertEqual(label.shape, ())
                self.assertEqual(label.dtype, torch.long)
                self.assertEqual(label.item(), i)

    def test_training_export_and_extraction(self):
        model = get_model("sms_cnn")
        self.assertEqual(model.task, "classification")
        self.assertIsInstance(get_criterion(model.task), torch.nn.CrossEntropyLoss)
        for batch in (1, 3):
            logits = model(encode_sms("hello").expand(batch, -1, -1, -1))
            self.assertEqual(logits.shape, (batch, 2))

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            corpus = root / "sms_spam" / "SMSSpamCollection"
            corpus.parent.mkdir()
            corpus.write_text("ham\thello\nspam\twin now\n", encoding="utf-8")
            with patch.object(train, "DATA_DIR", root), patch.object(train, "ARTIFACT_DIR", root):
                train.main(["--model", "sms_cnn", "--epochs", "1", "--batch-size", "2"])
            paths = resolve_exports("sms_cnn", root)
            extract_paths(paths)
            graph = json.loads((paths[0].with_suffix("") / "model.json").read_text())
            self.assertEqual(graph["inputs"][0]["shape"], [1, 128, 1, 160])
            self.assertEqual(graph["outputs"][0]["shape"], [1, 2])
            nodes = graph["nodes"]
            self.assertEqual([n["type"] for n in nodes],
                             ["Conv", "MaxPool", "Conv", "MaxPool", "Flatten", "Linear"])
            for index, shape, padding in ((0, [8, 128, 1, 5], 2), (2, [16, 8, 1, 3], 1)):
                conv = nodes[index]
                self.assertEqual(conv["weight"]["shape"], shape)
                self.assertEqual(conv["attributes"]["pads"], [0, padding, 0, padding])
                self.assertEqual(conv["activation"], "relu")
                pool = nodes[index + 1]["attributes"]
                self.assertEqual(pool["kernel_shape"], [1, 2])
                self.assertEqual(pool["strides"], [1, 2])
            self.assertEqual(nodes[-1]["weight"]["shape"], [2, 640])
            for layer in (nodes[0], nodes[2], nodes[-1]):
                for field in ("input", "weight", "output"):
                    quant = layer[field]
                    self.assertEqual((quant["type"], quant["zero_point"]), ("int8", 0))
                    self.assertGreater(quant["scale"], 0)
                self.assertEqual(layer["accumulator"]["type"], "int32")
