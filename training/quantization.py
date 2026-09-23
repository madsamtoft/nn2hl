import torch
from torch.ao.quantization import (
    QConfig,
    QConfigMapping,
    FakeQuantize,
    MovingAverageMinMaxObserver,
)

from torch.ao.quantization.backend_config import (
    get_qnnpack_backend_config,
)

from torch.ao.quantization.quantize_fx import prepare_qat_fx

def get_qat_qconfig():
    activation = FakeQuantize.with_args(
        observer=MovingAverageMinMaxObserver,
        quant_min=-128,
        quant_max=127,
        dtype=torch.qint8,
        qscheme=torch.per_tensor_symmetric,
        reduce_range=False,
        eps=2**-12,
    )

    weight = FakeQuantize.with_args(
        observer=MovingAverageMinMaxObserver,
        quant_min=-128,
        quant_max=127,
        dtype=torch.qint8,
        qscheme=torch.per_tensor_symmetric,
        reduce_range=False,
        eps=2**-12,
    )

    return QConfig(
        activation=activation,
        weight=weight,
    )

def prepare_qat(model, example_input):
    # This pipeline exports fake-quantized ONNX, without converting to packed
    # quantized CPU operators. Keep the QNNPACK graph configuration below even
    # on PyTorch builds that do not ship the QNNPACK execution engine.
    if 'qnnpack' in torch.backends.quantized.supported_engines:
        torch.backends.quantized.engine = 'qnnpack'

    model.train()

    qconfig_mapping = (
        QConfigMapping()
        .set_global(get_qat_qconfig())
    )

    backend_config = get_qnnpack_backend_config()

    return prepare_qat_fx(
        model,
        qconfig_mapping,
        (example_input.cpu(),),
        backend_config=backend_config,
    )
