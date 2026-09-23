import torch
from torch.utils.data import TensorDataset
from torchvision import datasets, transforms


def get_mnist(data_dir):
    dataset = datasets.MNIST(
        root=data_dir,
        train=True,
        download=True,
        transform=transforms.ToTensor(), 
    )

    example_input = torch.zeros(
        1,
        1,
        28,
        28,
        dtype=torch.float32,
    )

    return dataset, example_input

def get_tiny_conv(data_dir):
    '''Synthetic regression pairs; no download or data-directory writes.'''
    generator = torch.Generator().manual_seed(0)
    inputs = torch.rand(256, 1, 4, 4, generator=generator) * 2 - 1
    # Teach the diagonal 2x2 kernel without initializing the model to it.
    targets = inputs[:, :, :-1, :-1] + inputs[:, :, 1:, 1:]
    return TensorDataset(inputs, targets), torch.zeros(1, 1, 4, 4)


DATASETS = {
    'tiny_conv': get_tiny_conv,
    "mnist": get_mnist,
}


def get_dataset(name, data_dir):
    if name not in DATASETS:
        available = ", ".join(DATASETS.keys())

        raise ValueError(
            f"Unknown dataset '{name}'. "
            f"Available datasets: {available}"
        )

    return DATASETS[name](data_dir)
