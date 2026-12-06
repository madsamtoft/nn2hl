import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import numpy as np
import onnx

import torch
from torch.ao.quantization import FakeQuantize
from torch.utils.data import DataLoader, TensorDataset

from training import train
from extract.pipeline import extract_paths
from training.datasets import DATASETS, get_dataset
from training.extract import resolve_exports
from training.models import get_model, get_model_spec, model_names
from training.tasks import RunSettings, get_task
from training.tasks.gan import normalize_images
from training.tasks.standard import prepare_batch
from training.quantization import prepare_qat


class TrainingTasksTest(unittest.TestCase):
    def test_registered_model_datasets(self):
        for name in model_names():
            with self.subTest(model=name):
                self.assertIn(get_model_spec(name).dataset, DATASETS)
                self.assertEqual(train.parse_args(['--model', name]).model, name)
        for name in ('mnist', 'mlp', 'simple_mnist', 'denoising_cnn', 'small_resnet',
                     'gan', 'gan_generator', 'gan_discriminator'):
            self.assertEqual(get_model_spec(name).dataset, 'mnist')
        with self.assertRaisesRegex(ValueError, "Unknown model 'missing'.*Available models"):
            get_model('missing')

    def test_housing_regression_export_and_extraction(self):
        features = np.arange(32).reshape(4, 8)
        prices = np.array([1.25, 2.5, 3.75, 4.0])
        with tempfile.TemporaryDirectory() as tmp, patch(
            'training.datasets.fetch_california_housing', return_value=(features, prices)
        ), patch.object(train, 'ARTIFACT_DIR', Path(tmp)):
            dataset, _ = get_dataset('california_housing', Path(tmp))
            inputs, targets = next(iter(DataLoader(dataset, batch_size=len(prices))))
            prepared, labels = prepare_batch('regression', inputs, targets, torch.device('cpu'))
            torch.testing.assert_close(prepared, inputs)
            torch.testing.assert_close(labels, torch.tensor(prices, dtype=torch.float32)[:, None])
            self.assertEqual(get_model('housing_mlp')(prepared).shape, labels.shape)

            with contextlib.redirect_stdout(io.StringIO()):
                train.main(['--model', 'housing_mlp', '--epochs', '1', '--max-batches', '1'])
                paths = resolve_exports('housing_mlp', Path(tmp))
                extract_paths(paths)
            graph = json.loads((paths[0].with_suffix('') / 'model.json').read_text())
            self.assertEqual(graph['inputs'][0]['shape'], [1, 8])
            self.assertEqual(graph['outputs'][0]['shape'], [1, 1])
            self.assertTrue(graph['quantization'])

    def test_device_selection(self):
        with patch.object(torch.cuda, 'is_available', return_value=True):
            self.assertEqual(train.get_device('auto'), torch.device('cuda'))
            self.assertEqual(train.get_device('cuda'), torch.device('cuda'))
            self.assertEqual(train.get_device('cpu'), torch.device('cpu'))
        with patch.object(torch.cuda, 'is_available', return_value=False):
            self.assertEqual(train.get_device('auto'), torch.device('cpu'))
            with self.assertRaisesRegex(RuntimeError, 'CUDA requested but unavailable'):
                train.get_device('cuda')

    def test_normalization(self):
        torch.testing.assert_close(normalize_images(torch.tensor([0., .5, 1.])),
                                   torch.tensor([-1., 0., 1.]))

    def test_gan_exports_only_generator(self):
        torch.set_num_threads(1)
        for custom_output in (False, True):
            with self.subTest(custom_output=custom_output), tempfile.TemporaryDirectory() as tmp:
                artifacts = Path(tmp) / 'artifacts'
                output = Path(tmp) / 'custom' if custom_output else artifacts
                torch.manual_seed(0)
                dataset = TensorDataset(torch.rand(9, 1, 28, 28), torch.zeros(9, dtype=torch.long))
                args = ['train', '--model', 'gan', '--epochs', '1',
                        '--batch-size', '2']
                if custom_output:
                    args += ['--output-dir', str(output)]
                with patch.object(train, 'ARTIFACT_DIR', artifacts), patch('sys.argv', args), patch.object(train, 'get_device', return_value=torch.device('cpu')), \
                     patch.object(train, 'get_dataset', return_value=(dataset, torch.zeros(1, 1, 28, 28))), \
                     contextlib.redirect_stdout(io.StringIO()):
                    train.main()
                weights = 'gan_generator_qat.pt'
                model_file = 'gan_generator_int8.onnx'
                expected_files = {'gan_checkpoint.pt', weights, model_file}
                if not custom_output:
                    expected_files.add('gan_exports.json')
                self.assertEqual({p.name for p in output.iterdir()}, expected_files)
                if custom_output:
                    self.assertEqual({p.name for p in artifacts.iterdir()}, {'gan_exports.json'})
                manifest = json.loads((artifacts / 'gan_exports.json').read_text())
                self.assertEqual(manifest, {
                    'model': 'gan', 'qat': True,
                    'exports': [{'name': 'gan_generator',
                                 'onnx': str(Path('..') / 'custom' / model_file) if custom_output else model_file}],
                })
                self.assertEqual(resolve_exports('gan', artifacts), [(output / model_file).resolve()])
                graph = onnx.load(output / model_file)
                onnx.checker.check_model(graph)
                self.assertIn('QuantizeLinear', {n.op_type for n in graph.graph.node})
                checkpoint = torch.load(output / 'gan_checkpoint.pt', weights_only=True)
                for key in ('generator', 'discriminator', 'optimizer_g', 'optimizer_d'):
                    self.assertTrue(checkpoint[key])

    def test_standard_and_paired_qat_training(self):
        torch.set_num_threads(1)
        for name in ('mlp', 'simple_mnist', 'denoising_cnn', 'gan'):
            with self.subTest(model=name), tempfile.TemporaryDirectory() as tmp:
                # Fix initialization and batches: early GAN QAT clipping can
                # otherwise leave a network without gradients in a tiny run.
                torch.manual_seed(0)
                model = get_model(name)
                task = get_task(model.task)
                networks = task.networks(model, name, torch.zeros(1, 1, 28, 28))
                self.assertEqual([n.name for n in networks.values() if n.export],
                                 ["gan_generator" if name == "gan" else name])
                for record in networks.values():
                    record.module = prepare_qat(record.module, record.example_input)
                    self.assertTrue(any(isinstance(m, FakeQuantize) for m in record.module.modules()))
                before = {key: [p.detach().clone() for p in n.module.parameters()]
                          for key, n in networks.items()}
                loader = DataLoader(TensorDataset(torch.rand(9, 1, 28, 28),
                                    torch.zeros(9, dtype=torch.long)), batch_size=2)
                settings = RunSettings(torch.device('cpu'), 1, .001, Path(tmp))
                with contextlib.redirect_stdout(io.StringIO()):
                    task.train(networks, loader, settings)
                for key, record in networks.items():
                    self.assertTrue(any(not torch.equal(a, b) for a, b in
                                        zip(before[key], record.module.parameters())))
                    self.assertTrue(all(torch.isfinite(p).all() for p in record.module.parameters()))
                if name == 'gan':
                    checkpoint = torch.load(Path(tmp) / 'gan_checkpoint.pt', weights_only=True)
                    self.assertTrue(checkpoint['qat'])
                    for key in ('generator', 'discriminator'):
                        networks[key].module.load_state_dict(checkpoint[key], strict=True)
                    self.assertTrue(checkpoint['optimizer_g']['state'])
                    self.assertTrue(checkpoint['optimizer_d']['state'])


if __name__ == '__main__':
    unittest.main()
