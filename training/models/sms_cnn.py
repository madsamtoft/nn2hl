import torch
from torch import nn


class SMSCNN(nn.Module):
    task = "classification"

    def __init__(self):
        super().__init__()

        self.conv1 = nn.Conv2d(128, 8, kernel_size=(1, 5), padding=(0, 2))
        self.conv2 = nn.Conv2d(8, 16, kernel_size=(1, 3), padding=(0, 1))

        self.relu = nn.ReLU()
        self.pool = nn.MaxPool2d(kernel_size=(1, 2))

        self.fc = nn.Linear(16 * 40, 2)

    def forward(self, x):
        x = self.pool(self.relu(self.conv1(x)))
        x = self.pool(self.relu(self.conv2(x)))
        x = torch.flatten(x, 1)
        return self.fc(x)
