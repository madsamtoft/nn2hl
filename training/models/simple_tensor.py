import torch
from torch import nn


class SimpleTensor(nn.Module):
    """MNIST classifier with one trainable weight tensor."""

    task = "classification"

    def __init__(self):
        super().__init__()
        self.weight = nn.Parameter(torch.empty(784, 10))
        nn.init.xavier_uniform_(self.weight)

    def forward(self, x):
        return torch.flatten(x, 1) @ self.weight