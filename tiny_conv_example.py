import torch
from torch import nn

conv = nn.Conv2d(1, 1, kernel_size=2, bias=True)

with torch.no_grad():
    conv.weight.copy_(
        torch.tensor([[[[1., 0.], [0., 1.]]]])
    )
    conv.bias.zero_()

    x = torch.arange(1, 17, dtype=torch.float32).reshape(1, 1, 4, 4)
    print(conv(x))