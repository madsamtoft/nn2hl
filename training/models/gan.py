import torch
from torch import nn

class Generator(nn.Module): # noise -> generated 28x28 image
    """
    Simple GAN generator for MNIST.

    Input:
        [N, 100]

    Output:
        [N, 1, 28, 28]
    """

    task = "gan"

    def __init__(self):
        super().__init__()

        self.fc1 = nn.Linear(
            100,
            256,
        )

        self.relu1 = nn.ReLU()

        self.fc2 = nn.Linear(
            256,
            512,
        )

        self.relu2 = nn.ReLU()

        self.fc3 = nn.Linear(
            512,
            1024,
        )

        self.relu3 = nn.ReLU()

        self.fc4 = nn.Linear(
            1024,
            28 * 28,
        )

        self.tanh = nn.Tanh()

    def forward(self, x):
        x = self.fc1(x)
        x = self.relu1(x)

        x = self.fc2(x)
        x = self.relu2(x)

        x = self.fc3(x)
        x = self.relu3(x)

        x = self.fc4(x)
        x = self.tanh(x)

        x = torch.reshape(x, (-1, 1, 28, 28))

        return x
    
class Discriminator(nn.Module):   # image -> real/fake score
    """
    Simple GAN discriminator for MNIST.

    Input:
        [N, 1, 28, 28]

    Output:
        [N, 1]
    """

    task = "gan"

    def __init__(self):
        super().__init__()

        self.conv1 = nn.Conv2d(
            in_channels=1,
            out_channels=8,
            kernel_size=3,
            stride=2,
            padding=1,
        )

        self.leaky_relu1 = nn.LeakyReLU(0.2)

        self.conv2 = nn.Conv2d(
            in_channels=8,
            out_channels=16,
            kernel_size=3,
            stride=2,
            padding=1,
        )

        self.leaky_relu2 = nn.LeakyReLU(0.2)

        self.fc = nn.Linear(
            16 * 7 * 7,
            1,
        )

        self.sigmoid = nn.Sigmoid()

    def forward(self, x):
        x = self.conv1(x)
        x = self.leaky_relu1(x)

        x = self.conv2(x)
        x = self.leaky_relu2(x)

        x = torch.flatten(x, 1)
        x = self.fc(x)
        x = self.sigmoid(x)

        return x

class GAN(nn.Module):
    """Paired networks for adversarial training; export each network separately."""

    task = "gan"

    def __init__(self):
        super().__init__()
        self.generator = Generator()
        self.discriminator = Discriminator()

