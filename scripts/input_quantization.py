"""Generation-time external-input contract and exact ONNX UInt8 conversion table."""
import argparse
import hashlib
import json
from pathlib import Path

from verification.reference.provenance import sha256

MODES = ('quantized', 'raw-uint8')
MNIST_CONTRACT = 'mnist-totensor-f32-v1'
MODELS = ('simple_mnist_int8', 'mnist_int8', 'mlp_int8', 'gan_int8', 'small_resnet_int8')


def input_configuration(model, mode='quantized', contract=None, artifacts=Path('artifacts')):
    if mode not in MODES:
        raise ValueError(f'Unsupported FPGA input mode: {mode}')
    if mode == 'quantized':
        if contract:
            raise ValueError('Quantized input does not use an external preprocessing contract')
        return {'mode': mode}
    if contract != MNIST_CONTRACT or model not in MODELS:
        raise ValueError('Raw UInt8 requires an explicitly selected mnist-totensor-f32-v1 contract '
                         'and simple_mnist, mnist or mlp; other preprocessing is unsupported')
    # Import only for raw builds. Quantized builds keep their existing dependencies.
    import numpy as np
    import torch
    from PIL import Image
    from scripts.generate_digits import load_artifacts, preprocess_image
    from verification.reference.io import get_quantization
    from verification.reference.onnx_reference import quantize_reference

    if torch.get_default_dtype() != torch.float32:
        raise ValueError('MNIST ToTensor contract requires the default float32 dtype')
    metadata, _, _ = load_artifacts(model, Path(artifacts))
    import onnx
    graph = onnx.load(Path(artifacts) / f'{model}.onnx')
    consumers = [node for node in graph.graph.node if metadata['inputs'][0]['name'] in node.input]
    if len(consumers) != 1 or consumers[0].op_type != 'QuantizeLinear':
        raise ValueError('Ambiguous ONNX external input: expected one direct QuantizeLinear consumer')
    quant, _ = get_quantization(metadata)
    # Exercise the actual training transform, including all 256 possible values.
    pixels = np.resize(np.arange(256, dtype=np.uint8), (28, 28))
    floats = preprocess_image(Image.fromarray(pixels))
    expected = pixels.astype(np.float32) / np.float32(255)
    if floats.dtype != np.float32 or not np.array_equal(floats.reshape(28, 28), expected):
        raise ValueError('Training preprocessing differs from mnist-totensor-f32-v1')
    table = quantize_reference(floats, quant).reshape(-1)[:256].view(np.uint8).tolist()
    paths = [Path(artifacts) / model / 'model.json', Path(artifacts) / f'{model}.onnx']
    sources = [Path('scripts/input_quantization.py'), Path('scripts/generate_digits.py'), Path('training/datasets.py'),
               Path('verification/reference/onnx_reference.py'), Path('extract/quantization.py')]
    return {'mode': mode, 'contract': contract, 'model': model, 'input_quantization': quant,
            'lut': table, 'lut_sha256': hashlib.sha256(bytes(table)).hexdigest(),
            'artifact_sha256': {p.name: sha256(p) for p in paths},
            'source_sha256': {str(p): sha256(Path(__file__).resolve().parent.parent / p) for p in sources}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--model', required=True)
    parser.add_argument('--mode', choices=MODES, default='quantized')
    parser.add_argument('--contract')
    args = parser.parse_args()
    print(json.dumps(input_configuration(args.model, args.mode, args.contract), sort_keys=True))


if __name__ == '__main__':
    main()
