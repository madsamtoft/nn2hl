import torch.nn as nn

class SimpleMNIST(nn.Module):
    def __init__(self):
        super().__init__()

        self.conv = nn.Conv2d(
            in_channels=1,
            out_channels=8,
            kernel_size=3,
            stride=1,
            padding=0,
        )

        self.relu = nn.ReLU()

        self.flatten = nn.Flatten(start_dim=1)

        self.fc = nn.Linear(
            in_features=8 * 26 * 26,
            out_features=10,
        )

    def forward(self, x):
        x = self.conv(x)
        x = self.relu(x)
        x = self.flatten(x)
        x = self.fc(x)
        return x