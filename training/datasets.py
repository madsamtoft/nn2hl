import torch
from torchvision import datasets, transforms


def mnist_transform():
    return transforms.ToTensor()


def get_mnist(data_dir):
    dataset = datasets.MNIST(
        root=data_dir,
        train=True,
        download=True,
        transform=mnist_transform(),
    )

    example_input = torch.zeros(
        1,
        1,
        28,
        28,
        dtype=torch.float32,
    )

    return dataset, example_input

DATASETS = {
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
