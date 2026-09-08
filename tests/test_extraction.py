import contextlib
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import numpy as np
import onnx
from onnx import helper, numpy_helper, TensorProto
from training.extraction import extract


def fixture(operation='Tanh'):
    initializers = [numpy_helper.from_array(np.array(.1, np.float32), 'scale'),
                    numpy_helper.from_array(np.array(0, np.int8), 'zero')]
    nodes = [helper.make_node('QuantizeLinear', ['input', 'scale', 'zero'], ['xq']),
             helper.make_node('DequantizeLinear', ['xq', 'scale', 'zero'], ['xdq']),
             helper.make_node(operation, ['xdq'], ['activation']),
             helper.make_node('QuantizeLinear', ['activation', 'scale', 'zero'], ['yq']),
             helper.make_node('DequantizeLinear', ['yq', 'scale', 'zero'], ['output'])]
    graph = helper.make_graph(nodes, 'fixture',
                              [helper.make_tensor_value_info('input', TensorProto.FLOAT, [1])],
                              [helper.make_tensor_value_info('output', TensorProto.FLOAT, [1])], initializers)
    return helper.make_model(graph, opset_imports=[helper.make_opsetid('', 17)])


class ExtractionTest(unittest.TestCase):
    def test_paths_and_batch_validation(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            paths = [root / 'first.onnx', root / 'second.onnx']
            for path in paths:
                onnx.save(fixture(), path)
            with self.assertRaisesRegex(ValueError, 'stems must be unique'):
                extract.validate_paths([paths[0], paths[0]])
            with self.assertRaises(FileNotFoundError):
                extract.validate_paths([root / 'missing.onnx'])
            onnx.save(fixture('Sin'), paths[1])
            with patch('sys.argv', ['extract', *map(str, paths), '--skip-test-resources']), contextlib.redirect_stdout(io.StringIO()):
                with self.assertRaisesRegex(ValueError, 'Unsupported ONNX operator'):
                    extract.main()
            self.assertFalse(paths[0].with_suffix('').exists())
            onnx.save(fixture(), paths[1])
            with patch('sys.argv', ['extract', *map(str, paths)]), patch.object(extract, 'TEST_MODEL_DIR', root / 'resources'), contextlib.redirect_stdout(io.StringIO()):
                extract.main()
            for path in paths:
                self.assertEqual((path.with_suffix('') / 'model.json').read_bytes(),
                                 (root / 'resources' / path.stem / 'model.json').read_bytes())


if __name__ == '__main__':
    unittest.main()
