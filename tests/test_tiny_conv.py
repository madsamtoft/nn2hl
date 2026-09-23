import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import torch
from torch.utils.data import DataLoader

from training import extract, train
from training.datasets import get_dataset
from training.models import get_model
from training.quantization import prepare_qat
from training.tasks import RunSettings, get_task


class TinyConvTest(unittest.TestCase):
    def setUp(self):
        self.previous_threads = torch.get_num_threads()
        torch.set_num_threads(1)

    def tearDown(self):
        torch.set_num_threads(self.previous_threads)

    def test_dataset_shapes_targets_and_reproducibility(self):
        with tempfile.TemporaryDirectory() as tmp:
            dataset, example = get_dataset('tiny_conv', Path(tmp))
            repeated, _ = get_dataset('tiny_conv', Path(tmp))
            inputs, targets = dataset.tensors
            self.assertEqual(tuple(inputs.shape), (256, 1, 4, 4))
            self.assertEqual(tuple(targets.shape), (256, 1, 3, 3))
            self.assertEqual(tuple(example.shape), (1, 1, 4, 4))
            torch.testing.assert_close(inputs, repeated.tensors[0])
            kernel = torch.tensor([[[[1., 0.], [0., 1.]]]])
            torch.testing.assert_close(targets, torch.nn.functional.conv2d(inputs, kernel))
            self.assertEqual(list(Path(tmp).iterdir()), [])

    def test_qat_training_changes_parameters(self):
        with torch.random.fork_rng(), tempfile.TemporaryDirectory() as tmp:
            torch.manual_seed(0)
            dataset, example = get_dataset('tiny_conv', Path(tmp))
            model = get_model('tiny_conv')
            task = get_task(model.task)
            networks = task.networks(model, 'tiny_conv', example)
            network = networks['model']
            network.module = prepare_qat(network.module, example)
            before = [p.detach().clone() for p in network.module.parameters()]
            settings = RunSettings(torch.device('cpu'), 1, .03, Path(tmp),
                                   max_batches=2, qat=True)
            with contextlib.redirect_stdout(io.StringIO()):
                task.train(networks, DataLoader(dataset, batch_size=32), settings)
            self.assertTrue(any(not torch.equal(a, b) for a, b in
                                zip(before, network.module.parameters())))
            self.assertTrue(all(torch.isfinite(p).all() for p in network.module.parameters()))

    def test_wrong_dataset_is_rejected_before_loading(self):
        with patch('sys.argv', ['train', '--model', 'tiny_conv', '--dataset', 'mnist']), \
             patch.object(train, 'get_dataset') as load_dataset:
            with self.assertRaisesRegex(ValueError, 'requires --dataset tiny_conv'):
                train.main()
            load_dataset.assert_not_called()

    def test_training_manifest_and_extraction_produce_one_quantized_conv(self):
        with torch.random.fork_rng(), tempfile.TemporaryDirectory() as tmp:
            torch.manual_seed(0)
            artifacts = Path(tmp) / 'artifacts'
            args = ['train', '--model', 'tiny_conv', '--dataset', 'tiny_conv',
                    '--qat', '--epochs', '1', '--max-batches', '2', '--batch-size', '32']
            with patch.object(train, 'ARTIFACT_DIR', artifacts), \
                 patch('sys.argv', args), contextlib.redirect_stdout(io.StringIO()):
                train.main()
            paths = extract.resolve_exports('tiny_conv', artifacts)
            self.assertEqual(paths, [(artifacts / 'tiny_conv_int8.onnx').resolve()])
            with patch.object(extract, 'ARTIFACT_DIR', artifacts), \
                 patch('sys.argv', ['extract', '--model', 'tiny_conv', '--skip-test-resources']), \
                 contextlib.redirect_stdout(io.StringIO()):
                extract.main()
            output_dir = artifacts / 'tiny_conv_int8'
            description = json.loads((output_dir / 'model.json').read_text())
            self.assertEqual(description['inputs'][0]['shape'], [1, 1, 4, 4])
            self.assertEqual(description['outputs'][0]['shape'], [1, 1, 3, 3])
            self.assertEqual(len(description['nodes']), 1)
            node = description['nodes'][0]
            self.assertEqual(node['type'], 'Conv')
            self.assertIsNone(node['activation'])
            self.assertEqual(node['weight']['shape'], [1, 1, 2, 2])
            self.assertEqual(node['bias']['shape'], [1])
            for key in ('input', 'weight', 'output'):
                self.assertEqual(node[key]['bits'], 8)
                self.assertTrue(node[key]['signed'])
                self.assertEqual(node[key]['zero_point'], 0)
                self.assertGreater(node[key]['scale'], 0)
            self.assertEqual(node['bias']['bits'], 32)
            self.assertEqual(node['accumulator']['bits'], 32)
            self.assertAlmostEqual(node['bias']['scale'], node['input']['scale'] * node['weight']['scale'])
            self.assertAlmostEqual(node['requantization']['scale'],
                                   node['accumulator']['scale'] / node['output']['scale'])
            self.assertEqual(node['attributes']['kernel_shape'], [2, 2])
            self.assertEqual(node['attributes']['strides'], [1, 1])
            self.assertEqual(node['attributes']['pads'], [0, 0, 0, 0])
            self.assertEqual(node['attributes']['dilations'], [1, 1])
            self.assertEqual(node['attributes']['group'], 1)
            self.assertEqual(len(description['parameters']), 2)
            for parameter in description['parameters'].values():
                lines = (output_dir / parameter['file']).read_text().splitlines()
                self.assertEqual(len(lines), parameter['elements'])
                self.assertTrue(all(0 <= int(line, 16) < 2 ** parameter['bits'] for line in lines))


if __name__ == '__main__':
    unittest.main()
