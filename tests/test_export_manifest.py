import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import onnx
from onnx import TensorProto, helper

from training import extract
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
    def test_inference_selection_and_modes(self):
        for qat in (False, True):
            for model in ('gan', 'mlp'):
                for custom_output in (False, True):
                    with self.subTest(qat=qat, model=model, custom_output=custom_output), tempfile.TemporaryDirectory() as tmp:
                        root = Path(tmp)
                        artifacts = root / 'artifacts'
                        output = root / 'custom' if custom_output else artifacts
                        output.mkdir()
                        name = 'gan_generator' if model == 'gan' else model
                        networks = {'model': SimpleNamespace(name=name, export=True)}
                        if model == 'gan':
                            networks['discriminator'] = SimpleNamespace(name='gan_discriminator', export=False)
                            write_onnx(output / 'gan_discriminator_int8.onnx')
                        write_manifest(model, networks, output, artifacts, qat)
                        target = output / f'{name}{"_int8" if qat else ""}.onnx'
                        if not qat:
                            # A leftover PTQ export must not replace the manifest's FP32 export.
                            write_onnx(output / f'{name}_int8.onnx')
                        with self.assertRaisesRegex(FileNotFoundError, 'Inference artifact'):
                            resolve_exports(model, artifacts, require_qat=False)
                        if qat:
                            with self.assertRaisesRegex(FileNotFoundError, 'Inference artifact'):
                                resolve_exports(model, artifacts)
                        write_onnx(target)
                        self.assertEqual(resolve_exports(model, artifacts, require_qat=False), [target.resolve()])
                        if qat:
                            self.assertEqual(resolve_exports(model, artifacts), [target.resolve()])
                        else:
                            with self.assertRaisesRegex(ValueError, '--qat'):
                                resolve_exports(model, artifacts)

    def test_default_artifact_directory(self):
        with tempfile.TemporaryDirectory() as tmp:
            artifacts = Path(tmp)
            target = artifacts / 'mlp_int8.onnx'
            write_onnx(target)
            write_manifest('mlp', {'model': SimpleNamespace(name='mlp', export=True)},
                           artifacts, artifacts, qat=True)
            with patch.object(extract, 'ARTIFACT_DIR', artifacts):
                self.assertEqual(resolve_exports('mlp'), [target.resolve()])
                self.assertEqual(resolve_exports('mlp', None), [target.resolve()])

    def test_missing_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(FileNotFoundError, 'Rerun training'):
                resolve_exports('gan', Path(tmp))


if __name__ == '__main__':
    unittest.main()
