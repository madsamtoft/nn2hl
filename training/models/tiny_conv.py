from torch import nn


class TinyConv(nn.Module):
    '''One-channel 4x4-to-3x3 convolution for the first hardware export.'''

    task = 'regression'
    required_dataset = 'tiny_conv'

    def __init__(self):
        super().__init__()
        self.conv = nn.Conv2d(1, 1, kernel_size=2, stride=1, padding=0, bias=True)

    def forward(self, x):
        return self.conv(x)
