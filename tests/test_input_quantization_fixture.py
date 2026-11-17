"""Regression coverage for disposable raw-input fixture model selection."""
import unittest

import torch

from input_quantization_fixture import MODELS, prepare_inference
from scripts.generate_digits import MODELS as CLASSIFIERS


class InputQuantizationFixtureTest(unittest.TestCase):
    def test_raw_fixtures_use_supported_classifiers(self):
        self.assertEqual(MODELS, CLASSIFIERS)
        self.assertEqual(len(MODELS), 3)

    def test_gan_selects_traceable_inference_module_and_input_shape(self):
        with torch.random.fork_rng():
            network, example = prepare_inference('gan')
            self.assertIsInstance(network, torch.fx.GraphModule)
            self.assertEqual(tuple(example.shape), (1, 100))
            self.assertEqual(network.fc1.in_features, 100)
            with torch.no_grad():
                self.assertEqual(tuple(network(example).shape), (1, 1, 28, 28))


if __name__ == '__main__':
    unittest.main()
