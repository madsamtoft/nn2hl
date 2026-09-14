import contextlib
import io
import tempfile
import unittest
from itertools import product
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import onnx
from onnx import TensorProto, helper

from training import inspect_onnx
from training.export import write_manifest


def write_onnx(path, graph_name, qat=False, operation='Identity'):
    initializers = []
    nodes = [helper.make_node(operation, ['input'], ['output'])]
    if qat:
        initializers = [helper.make_tensor('scale', TensorProto.FLOAT, [], [0.1]),
                        helper.make_tensor('zero', TensorProto.INT8, [], [0])]
        nodes = [helper.make_node('QuantizeLinear', ['input', 'scale', 'zero'], ['quantized']),
                 helper.make_node('DequantizeLinear', ['quantized', 'scale', 'zero'], ['output'])]
    graph = helper.make_graph(
        nodes, graph_name,
        [helper.make_tensor_value_info('input', TensorProto.FLOAT, [1])],
        [helper.make_tensor_value_info('output', TensorProto.FLOAT, [1])],
        initializers,
    )
    onnx.save(helper.make_model(graph, opset_imports=[helper.make_opsetid('', 17)]), path)


class InspectionTest(unittest.TestCase):
    def test_manifest_inspection_selects_current_inference_export(self):
        for model, qat, custom_output in product(('gan', 'mlp'), (False, True), (False, True)):
            with self.subTest(model=model, qat=qat, custom_output=custom_output), tempfile.TemporaryDirectory() as tmp:
                artifacts = Path(tmp) / 'artifacts'
                output = Path(tmp) / 'custom' if custom_output else artifacts
                output.mkdir()
                name = 'gan_generator' if model == 'gan' else model
                networks = {'model': SimpleNamespace(name=name, export=True)}
                if model == 'gan':
                    networks['discriminator'] = SimpleNamespace(name='gan_discriminator', export=False)
                    write_onnx(output / 'gan_discriminator_int8.onnx', 'unexported_discriminator', qat=True)
                write_manifest(model, networks, output, artifacts, qat)
                target = output / f'{name}{"_int8" if qat else ""}.onnx'
                write_onnx(target, 'current_inference_export', qat)
                stale = output / f'{name}{"" if qat else "_int8"}.onnx'
                write_onnx(stale, 'stale_export', not qat)

                report = io.StringIO()
                with patch.object(inspect_onnx, 'ARTIFACT_DIR', artifacts), \
                     patch('sys.argv', ['inspect_onnx', '--model', model]), \
                     contextlib.redirect_stdout(report):
                    inspect_onnx.main()
                self.assertIn(str(target.resolve()), report.getvalue())
                self.assertIn('ONNX model is valid.', report.getvalue())
                self.assertIn('Graph name: current_inference_export', report.getvalue())
                self.assertNotIn('stale_export', report.getvalue())
                self.assertNotIn('unexported_discriminator', report.getvalue())
                self.assertEqual('QuantizeLinear: 1' in report.getvalue(), qat)

    def test_legacy_positional_artifact_name(self):
        with tempfile.TemporaryDirectory() as tmp:
            artifacts = Path(tmp)
            target = artifacts / 'gan_generator_int8.onnx'
            write_onnx(target, 'legacy_artifact', qat=True)
            report = io.StringIO()
            with patch.object(inspect_onnx, 'ARTIFACT_DIR', artifacts), \
                 patch('sys.argv', ['inspect_onnx', 'gan_generator_int8']), \
                 contextlib.redirect_stdout(report):
                inspect_onnx.main()
            self.assertIn(str(target), report.getvalue())
            self.assertIn('Graph name: legacy_artifact', report.getvalue())

    def test_requires_exactly_one_input(self):
        for args in ([], ['gan_generator_int8', '--model', 'gan'], ['mlp', 'gan'], ['--model']):
            with self.subTest(args=args), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    inspect_onnx.parse_args(args)
                self.assertEqual(error.exception.code, 2)

    def test_rejects_invalid_onnx(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / 'invalid.onnx'
            write_onnx(target, 'invalid_graph', operation='UnknownOperator')
            report = io.StringIO()
            with contextlib.redirect_stdout(report):
                with self.assertRaises(onnx.checker.ValidationError):
                    inspect_onnx.inspect_model(target)
            self.assertNotIn('ONNX model is valid.', report.getvalue())


if __name__ == '__main__':
    unittest.main()
