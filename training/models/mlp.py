import torch
from torch import nn

class MLP(nn.Module):
    """
    Fully-connected MNIST classifier.

    Input:
        [N, 1, 28, 28]

    Output:
        [N, 10]
    """

    task = "classification"
    def __init__(self):
        super().__init__()

        self.fc1 = nn.Linear(
            28 * 28,
            256,
            )

        self.relu1 = nn.ReLU()

        self.fc2 = nn.Linear(
            256,
            128,
        )

        self.relu2 = nn.ReLU()

        self.fc3 = nn.Linear(
            128,
            64,
        )

        self.relu3 = nn.ReLU()

        self.fc4 = nn.Linear(
            64,
            10,
        )

    def forward(self, x):
        x = torch.flatten(x, 1)

        x = self.fc1(x)
        x = self.relu1(x)

        x = self.fc2(x)
        x = self.relu2(x)

        x = self.fc3(x)
        x = self.relu3(x)

        x = self.fc4(x)

        return x

