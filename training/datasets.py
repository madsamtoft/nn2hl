import torch
from sklearn.datasets import fetch_california_housing
from sklearn.preprocessing import StandardScaler
from torch.utils.data import TensorDataset
from torchvision import datasets, transforms
from .sms_spam import get_sms_spam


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


def get_california_housing(data_dir):
    x, y = fetch_california_housing(
        data_home=data_dir,
        return_X_y=True,
    )

    x = StandardScaler().fit_transform(x)

    inputs = torch.tensor(x, dtype=torch.float32)
    targets = torch.tensor(y, dtype=torch.float32).reshape(-1, 1)

    dataset = TensorDataset(inputs, targets)

    example_input = torch.zeros(
        1,
        8,
        dtype=torch.float32,
    )

    return dataset, example_input


DATASETS = {
    "mnist": get_mnist,
    "sms_spam": get_sms_spam,
    "california_housing": get_california_housing
}


def get_dataset(name, data_dir):
    if name not in DATASETS:
        available = ", ".join(DATASETS.keys())

        raise ValueError(
            f"Unknown dataset '{name}'. "
            f"Available datasets: {available}"
        )

    return DATASETS[name](data_dir)
