import torch
from torch import nn


class ResidualBlock(nn.Module):
    """Two-convolution residual block with an optional projection shortcut."""

    def __init__(self, in_channels, out_channels, stride=1):
        super().__init__()
        self.conv1 = nn.Conv2d(in_channels, out_channels, kernel_size=3, stride=stride, padding=1)
        self.relu1 = nn.ReLU()
        self.conv2 = nn.Conv2d(out_channels, out_channels, kernel_size=3, padding=1)
        self.projection = (
            nn.Conv2d(in_channels, out_channels, kernel_size=1, stride=stride)
            if stride != 1 or in_channels != out_channels else nn.Identity()
        )
        self.relu2 = nn.ReLU()

    def forward(self, x):
        residual = self.projection(x)
        x = self.relu1(self.conv1(x))
        x = self.conv2(x)
        return self.relu2(torch.add(x, residual))


class SmallResNet(nn.Module):
    """Small residual classifier sized for 28x28 single-channel MNIST images.

    Input: [N, 1, 28, 28]
    Output: [N, 10]
    """

    task = "classification"

    def __init__(self):
        super().__init__()
        self.stem = nn.Conv2d(1, 16, kernel_size=3, padding=1)
        self.stem_relu = nn.ReLU()
        self.block1 = ResidualBlock(16, 16)
        self.block2 = ResidualBlock(16, 32, stride=2)
        self.block3 = ResidualBlock(32, 64, stride=2)
        self.fc = nn.Linear(64 * 7 * 7, 10)

    def forward(self, x):
        x = self.stem_relu(self.stem(x))
        x = self.block1(x)
        x = self.block2(x)
        x = self.block3(x)
        x = x.flatten(1)
        return self.fc(x)
