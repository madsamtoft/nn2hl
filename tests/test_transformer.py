"""Training/export/extraction contracts for single-head attention."""

import contextlib
import io
from pathlib import Path
import tempfile
import unittest

import numpy as np
import onnx
import onnxruntime as ort
import torch
from torch import nn
from torch.ao.quantization import disable_observer

from ci.generate_models import Graph
from extract.folding import fold_constant_transposes
from extract.graph import get_initializer_map, get_producer_map, extract_attributes
from extract.pipeline import extract_model
from extract.quantization import extract_quantization
from training.export import save_artifacts
from training.models.simple_transformer import SimpleTransformer, SingleHeadEncoder
from training.quantization import prepare_qat
from verification.reference.io import read_hex


def session(model):
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    # Evaluate the exported Q/DQ graph directly. ORT's QLinearAdd fusion rejects
    # PyTorch's valid one-element (rather than rank-zero) scale tensors.
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
    return ort.InferenceSession(model.SerializeToString(), options, providers=['CPUExecutionProvider'])


class TransformerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        torch.set_num_threads(1)
        cls.temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name)
        with torch.random.fork_rng(), contextlib.redirect_stdout(io.StringIO()):
            torch.manual_seed(19)
            cls.example = torch.randn(1, 1, 28, 28)
            cls.prepared = prepare_qat(SimpleTransformer(), cls.example)
            optimizer = torch.optim.SGD(cls.prepared.parameters(), lr=.001)
            loss = nn.functional.cross_entropy(cls.prepared(cls.example), torch.tensor([3]))
            loss.backward()
            optimizer.step()
            save_artifacts(cls.prepared, cls.example, cls.directory, 'transformer')
            cls.model = onnx.load(cls.directory / 'transformer_int8.onnx')
            cls.description = extract_model(cls.directory / 'transformer_int8.onnx', cls.directory / 'extracted')

    def test_encoder_matches_pytorch_with_matched_weights_and_gradients(self):
        with torch.random.fork_rng():
            torch.manual_seed(13)
            original = nn.TransformerEncoderLayer(16, 1, 32, dropout=0., batch_first=True)
            explicit = SingleHeadEncoder()
            with torch.no_grad():
                for i, projection in enumerate((explicit.query, explicit.key, explicit.value)):
                    projection.weight.copy_(original.self_attn.in_proj_weight[i*16:(i+1)*16])
                    projection.bias.copy_(original.self_attn.in_proj_bias[i*16:(i+1)*16])
                explicit.out_proj.load_state_dict(original.self_attn.out_proj.state_dict())
                for name in ('linear1', 'linear2', 'norm1', 'norm2'):
                    getattr(explicit, name).load_state_dict(getattr(original, name).state_dict())
            for batch in (1, 3):
                x = torch.randn(batch, 28, 16, requires_grad=True)
                y = x.detach().clone().requires_grad_()
                a, b = original(x), explicit(y)
                torch.testing.assert_close(a, b, rtol=1e-5, atol=1e-6)
                gradient = torch.randn_like(a)
                a.backward(gradient)
                b.backward(gradient)
                torch.testing.assert_close(x.grad, y.grad, rtol=1e-5, atol=2e-6)
            original.eval()
            explicit.eval()
            with torch.no_grad():
                torch.testing.assert_close(original(x), explicit(x), rtol=1e-5, atol=1e-6)

    def test_onnx_matches_frozen_qat_and_constant_fold_is_equivalent(self):
        onnx.checker.check_model(self.model, full_check=True)
        self.prepared.eval().apply(disable_observer)
        with torch.no_grad():
            expected = self.prepared(self.example).numpy()
        actual = session(self.model).run(None, {'input': self.example.numpy()})[0]
        # Multiplying already quantized attention scores by 1/4 creates exact
        # half-step ties. PyTorch fake-quant multiplies by the reciprocal scale,
        # whereas ONNX QuantizeLinear divides; float32 rounding can select the
        # neighboring integer. Bound this exported-QAT difference to one final
        # output step. The layout rewrite below must still be bit-exact.
        output_scale = self.description['nodes'][-1]['output']['scale']
        np.testing.assert_allclose(actual, expected, rtol=0, atol=output_scale + 1e-7)
        self.assertEqual(actual.shape, (1, 10))
        folded = fold_constant_transposes(self.model)
        onnx.checker.check_model(folded, full_check=True)
        np.testing.assert_array_equal(session(folded).run(None, {'input': self.example.numpy()})[0], actual)

    def test_extraction_preserves_attention_residuals_normalization_and_parameters(self):
        nodes = self.description['nodes']
        runtime = [n for n in nodes if n['type'] == 'MatMul' and 'inputs' in n]
        projections = [n for n in nodes if n['type'] == 'MatMul' and 'weight' in n]
        self.assertEqual(len(runtime), 2)
        self.assertEqual(len(projections), 7)
        self.assertTrue(all('bias' in n for n in projections))
        transpose, = [n for n in nodes if n['type'] == 'Transpose']
        self.assertEqual(transpose['attributes']['perm'], [0, 2, 1])
        self.assertEqual(runtime[0]['inputs'][1]['tensor'], transpose['output']['tensor'])
        softmax, = [n for n in nodes if n['type'] == 'Softmax']
        self.assertEqual(softmax['attributes']['axis'], -1)
        self.assertEqual(runtime[1]['inputs'][0]['tensor'], softmax['output']['tensor'])
        scale, = [n for n in nodes if n['type'] == 'Mul']
        self.assertEqual(scale['attributes']['value'], .25)
        self.assertEqual(len([n for n in nodes if n['type'] == 'Add']), 2)
        norms = [n for n in nodes if n['type'] == 'LayerNormalization']
        self.assertEqual(len(norms), 2)
        initializers = get_initializer_map(self.model)
        producers = get_producer_map(self.model)
        for node in norms:
            original = producers[node['output']['tensor']]
            self.assertEqual(node['attributes']['axis'], -1)
            self.assertEqual(node['attributes']['epsilon'], extract_attributes(original)['epsilon'])
            self.assertEqual(node['attributes']['stash_type'], 1)
            for i, key in ((1, 'scale'), (2, 'bias')):
                np.testing.assert_array_equal(node['affine'][key]['values'], initializers[original.input[i]])
        folded = fold_constant_transposes(self.model)
        initializers = get_initializer_map(folded)
        for node in projections:
            weight = node['weight']
            values = read_hex(self.directory / 'extracted' / weight['file'], weight['bits'], weight['signed'])
            expected = np.clip(np.round(initializers[weight['name']].astype(np.float64) / weight['scale'])
                               + weight['zero_point'], -128, 127)
            np.testing.assert_array_equal(values.reshape(weight['shape']), expected)
            bias = node['bias']
            values = read_hex(self.directory / 'extracted' / bias['file'], 32, True)
            np.testing.assert_array_equal(values, np.round(initializers[bias['name']] / bias['scale']))
        # Every arithmetic input/output needs an actual observed format, not a fabricated fallback.
        for node in nodes:
            for tensor in node.get('inputs', [node.get('input')]) + [node['output']]:
                if isinstance(tensor, dict):
                    self.assertGreater(tensor['scale'], 0)
                    self.assertEqual(tensor['type'], 'int8')
        observed = extract_quantization(self.model)
        for node in nodes:
            if node['type'] not in {'Flatten', 'Reshape', 'Transpose', 'Requantize'}:
                self.assertIn(node['output']['tensor'], observed)

    def test_per_channel_weight_transpose_preserves_values_axis_and_zero_points(self):
        with tempfile.TemporaryDirectory() as temporary, contextlib.redirect_stdout(io.StringIO()):
            root = Path(temporary)
            graph = Graph([1, 3], .125)
            values = np.array([[.25, -.5, .75], [1., -1.5, 2.]], dtype=np.float32)
            weight = graph.constant('weight', values, np.float32)
            rhs = graph.qdq(weight, 'weight_format', [.25, .5], [-3, 2])
            for node in graph.nodes[-2:]:
                node.attribute.append(onnx.helper.make_attribute('axis', 0))
            graph.nodes.append(onnx.helper.make_node('Transpose', [rhs], ['transposed'], name='weight_transpose', perm=[1, 0]))
            graph.op('MatMul', 'projection', 'transposed')
            graph.quantize('result_format', .25)
            path = root / 'model.onnx'
            graph.save(path, [1, 2])
            original = onnx.load(path)
            folded = fold_constant_transposes(original)
            example = np.array([[.5, -.25, .75]], dtype=np.float32)
            np.testing.assert_array_equal(session(original).run(None, {'input': example})[0],
                                          session(folded).run(None, {'input': example})[0])
            description = extract_model(path, root / 'extracted')
            node, = description['nodes']
            parameter = node['weight']
            self.assertEqual(parameter['axis'], 1)
            self.assertEqual(parameter['scale'], [.25, .5])
            self.assertEqual(parameter['zero_point'], [-3, 2])
            expected = (np.round(values / np.array([[.25], [.5]])) + np.array([[-3], [2]])).T
            actual = read_hex(root / 'extracted' / parameter['file'], 8, True).reshape(parameter['shape'])
            np.testing.assert_array_equal(actual, expected)
            self.assertEqual(description['parameters']['weight']['axis'], 0)
            self.assertEqual(description['parameters']['weight']['shape'], [2, 3])


if __name__ == '__main__':
    unittest.main()
