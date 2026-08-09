from .simple_mnist import SimpleMNIST

MODELS = {
    "simple_mnist": SimpleMNIST,
}

def get_model(name):
    if name not in MODELS:
        raise ValueError(
            f"Unknown model '{name}'. "
            f"Available models: {list(MODELS.keys())}"
        )
    return MODELS[name]()