import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace

from training.export import write_manifest
from training.extract import resolve_exports


class ManifestTest(unittest.TestCase):
    def test_inference_selection_and_modes(self):
        for qat in (False, True):
            for model in ('gan', 'mlp'):
                with self.subTest(qat=qat, model=model), tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    output = root / 'custom'
                    output.mkdir()
                    name = 'gan_generator' if model == 'gan' else model
                    networks = {'model': SimpleNamespace(name=name, export=True)}
                    if model == 'gan':
                        networks['discriminator'] = SimpleNamespace(name='gan_discriminator', export=False)
                        (output / 'gan_discriminator_int8.onnx').touch()
                    artifacts = root / 'artifacts'
                    write_manifest(model, networks, output, artifacts, qat)
                    with self.assertRaisesRegex(FileNotFoundError, 'Quantized inference artifact'):
                        resolve_exports(model, artifacts)
                    target = output / f'{name}_int8.onnx'
                    target.touch()
                    self.assertEqual(resolve_exports(model, artifacts), [target.resolve()])

    def test_missing_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(FileNotFoundError, 'Rerun training'):
                resolve_exports('gan', Path(tmp))


if __name__ == '__main__':
    unittest.main()
