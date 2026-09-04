import torch
from torch import nn


class SimpleMNIST(nn.Module):
    def __init__(self):
        super().__init__()

        self.conv = nn.Conv2d(
            in_channels=1,
            out_channels=8,
            kernel_size=3,
        )

        self.relu = nn.ReLU()

        self.fc = nn.Linear(
            8 * 26 * 26,
            10,
            )

    def forward(self, x):
        x = self.conv(x)
        x = self.relu(x)
        x = torch.flatten(x, 1)
        x = self.fc(x)

        return x


MODELS = {
    "simple_mnist": SimpleMNIST,
}


def get_model(name):
    if name not in MODELS:
        available = ", ".join(MODELS.keys())

        raise ValueError(
            f"Unknown model '{name}'. "
            f"Available models: {available}"
        )

    return MODELS[name]()