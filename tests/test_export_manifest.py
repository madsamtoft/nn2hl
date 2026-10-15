import tempfile
import json
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import onnx
from onnx import TensorProto, helper

from extract import paths as extract
from training.export import write_manifest
from training.extract import resolve_exports


def write_onnx(path):
    graph = helper.make_graph(
        [helper.make_node('Identity', ['input'], ['output'])],
        path.stem,
        [helper.make_tensor_value_info('input', TensorProto.FLOAT, [1])],
        [helper.make_tensor_value_info('output', TensorProto.FLOAT, [1])],
    )
    onnx.save(helper.make_model(graph, opset_imports=[helper.make_opsetid('', 17)]), path)


class ManifestTest(unittest.TestCase):
    def test_inference_selection(self):
        for model in ('gan', 'mlp'):
            for custom_output in (False, True):
                with self.subTest(model=model, custom_output=custom_output), tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    artifacts = root / 'artifacts'
                    output = root / 'custom' if custom_output else artifacts
                    output.mkdir()
                    name = 'gan_generator' if model == 'gan' else model
                    networks = {'model': SimpleNamespace(name=name, export=True)}
                    if model == 'gan':
                        networks['discriminator'] = SimpleNamespace(name='gan_discriminator', export=False)
                        write_onnx(output / 'gan_discriminator_int8.onnx')
                    write_manifest(model, networks, output, artifacts)
                    target = output / f'{name}_int8.onnx'
                    # An old FP32 export cannot substitute for the declared QAT export.
                    write_onnx(output / f'{name}.onnx')
                    with self.assertRaisesRegex(FileNotFoundError, 'Inference artifact'):
                        resolve_exports(model, artifacts)
                    write_onnx(target)
                    self.assertEqual(resolve_exports(model, artifacts), [target.resolve()])

    def test_default_artifact_directory(self):
        with tempfile.TemporaryDirectory() as tmp:
            artifacts = Path(tmp)
            target = artifacts / 'mlp_int8.onnx'
            write_onnx(target)
            write_manifest('mlp', {'model': SimpleNamespace(name='mlp', export=True)},
                artifacts, artifacts)
            with patch.object(extract, 'ARTIFACT_DIR', artifacts):
                self.assertEqual(resolve_exports('mlp'), [target.resolve()])
                self.assertEqual(resolve_exports('mlp', None), [target.resolve()])

    def test_missing_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(FileNotFoundError, 'Rerun training'):
                resolve_exports('gan', Path(tmp))

    def test_rejects_non_qat_or_inconsistent_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for manifest in ({'model': 'mlp', 'qat': False, 'exports': [{'onnx': 'model.onnx'}]},
                             {'model': 'other', 'qat': True, 'exports': [{'onnx': 'model.onnx'}]},
                             {'model': 'mlp', 'qat': True, 'exports': []}):
                (root / 'mlp_exports.json').write_text(json.dumps(manifest))
                with self.assertRaisesRegex(ValueError, 'Invalid export manifest'):
                    resolve_exports('mlp', root)


if __name__ == '__main__':
    unittest.main()
