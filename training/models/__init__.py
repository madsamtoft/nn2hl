from .mlp import MLP
from .tiny_conv import TinyConv
from .simple_mnist import SimpleMNIST
from .denoising_cnn import DenoisingCNN
from .gan import GAN, Generator, Discriminator

MODELS = {
    'tiny_conv': TinyConv,
    "gan": GAN,
    "mlp": MLP,
    "simple_mnist": SimpleMNIST,
    "denoising_cnn": DenoisingCNN,
    "gan_generator": Generator,
    "gan_discriminator": Discriminator,
}

def get_model(name):
    if name not in MODELS:
        available = ", ".join(MODELS.keys())

        raise ValueError(
            f"Unknown model '{name}'. "
            f"Available models: {available}"
        )

    return MODELS[name]()
