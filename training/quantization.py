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
    torch.backends.quantized.engine = "qnnpack"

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