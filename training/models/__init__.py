from dataclasses import dataclass
from typing import Callable

from torch import nn

from .mlp import MLP
from .simple_mnist import SimpleMNIST
from .mnist import MNISTCNN
from .small_resnet import SmallResNet
from .denoising_cnn import DenoisingCNN
from .gan import GAN, Generator, Discriminator
from .simple_transformer import SimpleTransformer


@dataclass(frozen=True)
class ModelSpec:
    factory: Callable[[], nn.Module]
    datasets: tuple[str, ...]


MODEL_SPECS = {
    "gan": ModelSpec(GAN, ("mnist",)),
    "mlp": ModelSpec(MLP, ("mnist",)),
    "simple_mnist": ModelSpec(SimpleMNIST, ("mnist",)),
    "mnist": ModelSpec(MNISTCNN, ("mnist",)),
    "small_resnet": ModelSpec(SmallResNet, ("mnist",)),
    "denoising_cnn": ModelSpec(DenoisingCNN, ("mnist",)),
    "gan_generator": ModelSpec(Generator, ("mnist",)),
    "gan_discriminator": ModelSpec(Discriminator, ("mnist",)),
    "simple_transformer" : ModelSpec(SimpleTransformer, ("mnist",))
}


# Retain the original public registry for callers that import MODELS directly.
MODELS = {name: spec.factory for name, spec in MODEL_SPECS.items()}


def model_names():
    return tuple(MODEL_SPECS)


def get_model(name, dataset=None):
    if name not in MODEL_SPECS:
        available = ", ".join(model_names())

        raise ValueError(
            f"Unknown model '{name}'. "
            f"Available models: {available}"
        )

    spec = MODEL_SPECS[name]
    if dataset is not None and dataset not in spec.datasets:
        supported = ", ".join(spec.datasets)
        raise ValueError(
            f"Model '{name}' does not support dataset '{dataset}'. "
            f"Supported datasets: {supported}"
        )

    return spec.factory()
