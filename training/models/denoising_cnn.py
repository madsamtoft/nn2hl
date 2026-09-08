import torch
from torch import nn

class DenoisingCNN(nn.Module):
    """
    Small convolutional image denoiser.

    Input:
        [N, 1, 28, 28]

    Output:
        [N, 1, 28, 28]
    """

    task = "denoising"

    def __init__(self):
        super().__init__()

        self.conv1 = nn.Conv2d(
            in_channels=1,
            out_channels=8,
            kernel_size=3,
            padding=1,
        )

        self.relu1 = nn.ReLU()

        self.conv2 = nn.Conv2d(
            in_channels=8,
            out_channels=8,
            kernel_size=3,
            padding=1,
        )

        self.relu2 = nn.ReLU()

        self.conv3 = nn.Conv2d(
            in_channels=8,
            out_channels=1,
            kernel_size=3,
            padding=1,
        )

    def forward(self, x):
        x = self.conv1(x)
        x = self.relu1(x)

        x = self.conv2(x)
        x = self.relu2(x)

        x = self.conv3(x)

        return x

