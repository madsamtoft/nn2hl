from dataclasses import dataclass
from typing import Callable

from torch import nn

from .mlp import MLP
from .housing_mlp import HousingMLP
from .simple_mnist import SimpleMNIST
from .mnist import MNISTCNN
from .small_resnet import SmallResNet
from .denoising_cnn import DenoisingCNN
from .sms_cnn import SMSCNN
from .gan import GAN, Generator, Discriminator


@dataclass(frozen=True)
class ModelSpec:
    factory: Callable[[], nn.Module]
    dataset: str


MODEL_SPECS = {
    "gan": ModelSpec(GAN, "mnist"),
    "mlp": ModelSpec(MLP, "mnist"),
    "housing_mlp": ModelSpec(HousingMLP, "california_housing"),
    "simple_mnist": ModelSpec(SimpleMNIST, "mnist"),
    "mnist": ModelSpec(MNISTCNN, "mnist"),
    "small_resnet": ModelSpec(SmallResNet, "mnist"),
    "denoising_cnn": ModelSpec(DenoisingCNN, "mnist"),
    "sms_cnn": ModelSpec(SMSCNN, "sms_spam"),
    "gan_generator": ModelSpec(Generator, "mnist"),
    "gan_discriminator": ModelSpec(Discriminator, "mnist"),
}


# Retain the original public registry for callers that import MODELS directly.
MODELS = {name: spec.factory for name, spec in MODEL_SPECS.items()}


def model_names():
    return tuple(MODEL_SPECS)


def get_model_spec(name):
    if name not in MODEL_SPECS:
        available = ", ".join(model_names())

        raise ValueError(
            f"Unknown model '{name}'. "
            f"Available models: {available}"
        )

    return MODEL_SPECS[name]


def get_model(name):
    return get_model_spec(name).factory()
