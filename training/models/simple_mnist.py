import torch
from torch import nn

class SimpleMNIST(nn.Module):
    """
    Small convolutional MNIST classifier.

    Input:
        [N, 1, 28, 28]

    Output:
        [N, 10]
    """

    task = "classification"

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

