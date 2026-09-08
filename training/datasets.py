import torch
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

def get_gan_dataset(data_dir):
    dataset = datasets.MNIST(
        root=data_dir,
        train=True,
        download=True,
        transform=transforms.Compose([
        transforms.ToTensor(),
        transforms.Normalize((0.5,), (0.5,)),
]),
    )

    example_input = torch.zeros(
        1, #batch size
        1,  #channels
        28, #height
        28, #width
        dtype=torch.float32,
    )

    return dataset, example_input
    

DATASETS = {
    "mnist": get_mnist,
    "gan": get_gan_dataset,
}


def get_dataset(name, data_dir):
    if name not in DATASETS:
        available = ", ".join(DATASETS.keys())

        raise ValueError(
            f"Unknown dataset '{name}'. "
            f"Available datasets: {available}"
        )

    return DATASETS[name](data_dir)