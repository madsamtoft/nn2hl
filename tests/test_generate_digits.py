"""UART preprocessing tests use disposable QAT artifacts and tiny local MNIST IDX files."""

import contextlib
import io
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest

import numpy as np
import onnx
from PIL import Image
import torch

from scripts import generate_digits as generator
from scripts.fpga_uart import load_tensor
from training.datasets import get_mnist
from training.export import save_artifacts
from training.models import get_model
from training.quantization import prepare_qat
from extract.pipeline import extract_model
from verification.reference.graph import generate_node_references
from verification.reference.io import read_hex
from verification.reference.onnx_reference import create_model_session, quantize_reference


class GenerateDigitsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.root = Path(cls.temporary.name)
        cls.artifacts = cls.root / 'artifacts'
        cls.artifacts.mkdir()
        cls.data = cls.root / 'data'
        raw = cls.data / 'MNIST' / 'raw'
        raw.mkdir(parents=True)
        # Every possible pixel value, with asymmetric row/column data and repeated labels.
        cls.pixels = np.tile(np.arange(256, dtype=np.uint8), 4)[:784].reshape(28, 28)
        images = np.stack([np.zeros((28, 28), np.uint8), cls.pixels, np.flipud(cls.pixels)])
        for prefix in ('train', 't10k'):
            (raw / f'{prefix}-images-idx3-ubyte').write_bytes(
                struct.pack('>IIII', 2051, 3, 28, 28) + images.tobytes())
            (raw / f'{prefix}-labels-idx1-ubyte').write_bytes(struct.pack('>II', 2049, 3) + bytes([8, 5, 5]))
        # Calibration only: no optimizer/training, no permanent weights or exports touched.
        with torch.random.fork_rng(), contextlib.redirect_stdout(io.StringIO()):
            torch.manual_seed(7)
            for index, model in enumerate(generator.MODELS):
                example = torch.zeros(1, 1, 28, 28)
                network = prepare_qat(get_model(model.removesuffix('_int8')), example)
                with torch.no_grad():
                    network(torch.linspace(0, (index + 1) / 3, 784).reshape(1, 1, 28, 28))
                save_artifacts(network, example, cls.artifacts, model.removesuffix('_int8'))
                extract_model(cls.artifacts / f'{model}.onnx', cls.artifacts / model)

    def generate(self, name, model='mnist_int8', **kwargs):
        output = self.root / name
        with contextlib.redirect_stdout(io.StringIO()):
            report = generator.generate_uart_tests(output, [5], model=model,
                artifacts=self.artifacts, data_dir=self.data, **kwargs)
        return output, report

    def test_all_classifiers_match_training_onnx_input_integer_oracle_and_uart_loader(self):
        training, _ = get_mnist(self.data)
        training_input, label = training[1]
        self.assertEqual(label, 5)
        scales = set()
        for model in generator.MODELS:
            with self.subTest(model=model):
                output, report = self.generate(model, model, pytorch=True)
                scales.add(report['input_quantization']['scale'])
                np.testing.assert_array_equal(np.asarray(Image.open(output / '5.png')), self.pixels)
                actual_float = np.load(output / '5.input-float.npy')
                np.testing.assert_array_equal(actual_float, training_input.unsqueeze(0).numpy())
                self.assertEqual(actual_float.dtype, np.float32)
                expected = quantize_reference(actual_float, report['input_quantization'])
                encoded = load_tensor(output / '5.hex', 'hex')
                self.assertEqual(len(encoded), 784)
                self.assertEqual(encoded, expected.tobytes(order='C'))
                self.assertEqual(encoded, load_tensor(output / '5.bin', 'binary'))
                np.testing.assert_array_equal(read_hex(output / '5.hex', 8, True), expected.reshape(-1))
                self.assertTrue(all(len(token) == 2 for token in (output / '5.hex').read_text().split()))

                # Compare directly with the original exported graph's input Q node.
                graph = onnx.load(self.artifacts / f'{model}.onnx')
                quantizer = next(n for n in graph.graph.node
                                 if n.op_type == 'QuantizeLinear' and n.input[0] == graph.graph.input[0].name)
                graph.graph.output.append(onnx.helper.make_tensor_value_info(
                    quantizer.output[0], onnx.TensorProto.INT8, [1, 1, 28, 28]))
                with tempfile.TemporaryDirectory() as scratch:
                    debug_path = Path(scratch) / 'input-debug.onnx'
                    onnx.save(graph, debug_path)
                    debug = create_model_session(debug_path)
                    onnx_input_int8 = debug.run([quantizer.output[0]], {graph.graph.input[0].name: actual_float})[0]
                np.testing.assert_array_equal(expected, onnx_input_int8)
                metadata, parameters, session = generator.load_artifacts(model, self.artifacts)
                with tempfile.TemporaryDirectory() as scratch:
                    tensors = generate_node_references(metadata, parameters, {'input': expected},
                        Path(scratch), 0, generator.PRECISION)
                integer_output = tensors[metadata['outputs'][0]['tensor']].reshape(-1)
                np.testing.assert_array_equal(read_hex(output / '5.expected.hex', 8, True), integer_output)
                onnx_output = session.run(None, {'input': actual_float})[0]
                np.testing.assert_array_equal(np.load(output / '5.onnx.npy'), onnx_output)
                np.testing.assert_array_equal(read_hex(output / '5.onnx.hex', 8, True),
                                              quantize_reference(onnx_output, report['output_quantization']).reshape(-1))
                sample = report['samples'][0]
                self.assertEqual(sample['test_index'], 1)
                self.assertEqual(sample['onnx_original_vs_replay']['different_elements'], 0)
                # PyTorch/export differences are measured exactly, never hidden by tolerances.
                torch_output = np.load(output / '5.pytorch.npy')
                comparison = generator.compare(quantize_reference(torch_output, report['output_quantization']),
                                               quantize_reference(onnx_output, report['output_quantization']))
                self.assertEqual(sample['pytorch_vs_onnx_int8'], comparison)
                self.assertIn('pytorch_input_vs_onnx_int8', sample)
        self.assertEqual(len(scales), 3)  # No model-specific input scale is hardcoded.

    def test_round_even_saturation_and_signed_hex(self):
        q = {'type': 'int8', 'scale': .125, 'zero_point': -7}
        # Ties at half-steps, immediately adjacent floats, clipping at both ends.
        values = np.array([-100., -.3125, -.1875, .0625, .1875, 100.], np.float32)
        actual = quantize_reference(values, q)
        np.testing.assert_array_equal(actual, np.array([-128, -9, -9, -7, -5, 127], np.int8))
        neighbors = np.array([np.nextafter(np.float32(.0625), np.float32(0)),
                              np.nextafter(np.float32(.0625), np.float32(1))])
        np.testing.assert_array_equal(quantize_reference(neighbors, q), [-7, -6])
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / 'signed.hex'
            generator.write_hex(path, actual)
            self.assertEqual(load_tensor(path, 'hex'), bytes([0x80, 0xF7, 0xF7, 0xF9, 0xFB, 0x7F]))
            np.testing.assert_array_equal(read_hex(path, 8, True), actual)

    def test_deterministic_selection_and_explicit_index(self):
        first, _ = self.generate('first')
        second, _ = self.generate('second')
        for path in first.iterdir():
            self.assertEqual(path.read_bytes(), (second / path.name).read_bytes())
        selected, report = self.generate('selected', sample_index=2)
        self.assertEqual(report['samples'][0]['test_index'], 2)
        np.testing.assert_array_equal(np.asarray(Image.open(selected / '5.png')), np.flipud(self.pixels))
        with self.assertRaisesRegex(ValueError, 'requested label'):
            self.generate('wrong-label', sample_index=0)

    def test_failures_preserve_samples_and_permanent_fixtures(self):
        output, _ = self.generate('preserved')
        before = {p.name: p.read_bytes() for p in output.iterdir()}
        with self.assertRaises(FileExistsError):
            self.generate('preserved')
        self.assertEqual(before, {p.name: p.read_bytes() for p in output.iterdir()})
        for path in (generator.ROOT / 'verification/vectors/manual-test', self.artifacts / 'manual-test'):
            with self.assertRaisesRegex(ValueError, 'outside'):
                generator.generate_uart_tests(path, [5], model='mnist_int8', artifacts=self.artifacts)
        with self.assertRaisesRegex(ValueError, 'preprocessing'):
            generator.load_artifacts('unknown_int8', self.artifacts)
        for image in (Image.new('RGB', (28, 28)), Image.new('L', (27, 28))):
            with self.assertRaisesRegex(ValueError, '28x28 grayscale'):
                generator.preprocess_image(image)

    def test_reject_mismatched_shapes_quantization_and_checkpoint(self):
        path = self.artifacts / 'mnist_int8/model.json'
        original = path.read_text()
        try:
            for change in ('shape', 'scale', 'type', 'zero_point'):
                metadata = json.loads(original)
                if change == 'shape':
                    metadata['inputs'][0]['shape'] = [1, 784]
                elif change == 'scale':
                    metadata['quantization']['input']['scale'] *= 2
                elif change == 'type':
                    metadata['quantization']['input']['type'] = 'uint8'
                else:
                    metadata['quantization']['input']['zero_point'] = 128
                path.write_text(json.dumps(metadata))
                with self.subTest(change=change), self.assertRaises(ValueError):
                    self.generate('invalid-' + change)
        finally:
            path.write_text(original)
        q = json.loads(original)['quantization']['input']
        q['scale'] *= 2
        with self.assertRaisesRegex(ValueError, 'checkpoint input quantization'):
            generator.load_pytorch('mnist_int8', self.artifacts, q)

    def test_classification_error_is_separate_from_numerical_mismatch(self):
        actual = np.zeros((1, 10), np.int8)
        actual[0, 4] = 127
        self.assertFalse(generator.prediction(actual, 5)['matches_label'])
        self.assertEqual(generator.compare(actual, actual)['different_elements'], 0)

    def test_direct_script_and_module_entry_points(self):
        for entry in (['scripts/generate_digits.py'], ['-m', 'scripts.generate_digits']):
            result = subprocess.run([sys.executable, '-B', *entry, '--help'],
                                    capture_output=True, text=True, check=True)
            self.assertIn('--model', result.stdout)


if __name__ == '__main__':
    unittest.main()
