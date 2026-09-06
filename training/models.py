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

MODELS = {
    "mlp": MLP,
    "simple_mnist": SimpleMNIST,
    "denoising_cnn": DenoisingCNN,
}


def get_model(name):
    if name not in MODELS:
        available = ", ".join(MODELS.keys())

        raise ValueError(
            f"Unknown model '{name}'. "
            f"Available models: {available}"
        )

    return MODELS[name]()