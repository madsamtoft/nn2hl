import contextlib
import io
import json
import tempfile
import unittest
from itertools import product
from pathlib import Path
from unittest.mock import patch

import onnx

import torch
from torch.ao.quantization import FakeQuantize
from torch.utils.data import DataLoader, TensorDataset

from training import train
from training.extract import resolve_exports
from training.models import get_model
from training.tasks import RunSettings, get_task
from training.tasks.gan import normalize_images
from training.quantization import prepare_qat


class TrainingTasksTest(unittest.TestCase):
    def test_normalization(self):
        torch.testing.assert_close(normalize_images(torch.tensor([0., .5, 1.])),
                                   torch.tensor([-1., 0., 1.]))

    def test_gan_exports_only_generator(self):
        torch.set_num_threads(1)
        for qat, custom_output in product((False, True), repeat=2):
            with self.subTest(qat=qat, custom_output=custom_output), tempfile.TemporaryDirectory() as tmp:
                artifacts = Path(tmp) / 'artifacts'
                output = Path(tmp) / 'custom' if custom_output else artifacts
                torch.manual_seed(0)
                dataset = TensorDataset(torch.rand(9, 1, 28, 28), torch.zeros(9, dtype=torch.long))
                args = ['train', '--model', 'gan', '--dataset', 'mnist', '--epochs', '1',
                        '--batch-size', '2'] + (['--qat'] if qat else [])
                if custom_output:
                    args += ['--output-dir', str(output)]
                with patch.object(train, 'ARTIFACT_DIR', artifacts), patch('sys.argv', args), patch.object(train, 'get_device', return_value=torch.device('cpu')), \
                     patch.object(train, 'get_dataset', return_value=(dataset, torch.zeros(1, 1, 28, 28))), \
                     contextlib.redirect_stdout(io.StringIO()):
                    train.main()
                weights = 'gan_generator_qat.pt' if qat else 'gan_generator.pt'
                model_file = 'gan_generator_int8.onnx' if qat else 'gan_generator.onnx'
                expected_files = {'gan_checkpoint.pt', weights, model_file}
                if not custom_output:
                    expected_files.add('gan_exports.json')
                self.assertEqual({p.name for p in output.iterdir()}, expected_files)
                if custom_output:
                    self.assertEqual({p.name for p in artifacts.iterdir()}, {'gan_exports.json'})
                manifest = json.loads((artifacts / 'gan_exports.json').read_text())
                self.assertEqual(manifest, {
                    'model': 'gan', 'qat': qat,
                    'exports': [{'name': 'gan_generator',
                                 'onnx': str(Path('..') / 'custom' / model_file) if custom_output else model_file}],
                })
                if qat:
                    self.assertEqual(resolve_exports('gan', artifacts), [(output / model_file).resolve()])
                graph = onnx.load(output / model_file)
                onnx.checker.check_model(graph)
                self.assertEqual('QuantizeLinear' in {n.op_type for n in graph.graph.node}, qat)
                checkpoint = torch.load(output / 'gan_checkpoint.pt', weights_only=True)
                for key in ('generator', 'discriminator', 'optimizer_g', 'optimizer_d'):
                    self.assertTrue(checkpoint[key])

    def test_standard_and_paired_training_in_both_modes(self):
        torch.set_num_threads(1)
        for name in ('mlp', 'simple_mnist', 'denoising_cnn', 'gan'):
            for qat in (False, True):
                with self.subTest(model=name, qat=qat), tempfile.TemporaryDirectory() as tmp:
                    # Fix initialization and batches: early GAN QAT clipping can
                    # otherwise leave a network without gradients in a tiny run.
                    torch.manual_seed(0)
                    model = get_model(name)
                    task = get_task(model.task)
                    networks = task.networks(model, name, torch.zeros(1, 1, 28, 28))
                    self.assertEqual([n.name for n in networks.values() if n.export],
                                     ["gan_generator" if name == "gan" else name])
                    for record in networks.values():
                        if qat:
                            record.module = prepare_qat(record.module, record.example_input)
                        self.assertEqual(any(isinstance(m, FakeQuantize) for m in record.module.modules()), qat)
                    before = {key: [p.detach().clone() for p in n.module.parameters()]
                              for key, n in networks.items()}
                    loader = DataLoader(TensorDataset(torch.rand(9, 1, 28, 28),
                                        torch.zeros(9, dtype=torch.long)), batch_size=2)
                    settings = RunSettings(torch.device('cpu'), 1, .001, Path(tmp), qat=qat)
                    with contextlib.redirect_stdout(io.StringIO()):
                        task.train(networks, loader, settings)
                    for key, record in networks.items():
                        self.assertTrue(any(not torch.equal(a, b) for a, b in
                                            zip(before[key], record.module.parameters())))
                        self.assertTrue(all(torch.isfinite(p).all() for p in record.module.parameters()))
                    if name == 'gan':
                        checkpoint = torch.load(Path(tmp) / 'gan_checkpoint.pt', weights_only=True)
                        self.assertEqual(checkpoint['qat'], qat)
                        for key in ('generator', 'discriminator'):
                            networks[key].module.load_state_dict(checkpoint[key], strict=True)
                        self.assertTrue(checkpoint['optimizer_g']['state'])
                        self.assertTrue(checkpoint['optimizer_d']['state'])


if __name__ == '__main__':
    unittest.main()
