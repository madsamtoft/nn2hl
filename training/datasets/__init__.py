from .mnist import get_dataloaders as get_mnist

DATASETS = {
    "mnist": get_mnist,
}

def get_dataset(name, data_dir, batch_size):
    if name not in DATASETS:
        raise ValueError(
            f"Unknown dataset '{name}'. "
            f"Available datasets: {list(DATASETS.keys())}"
        )
    return DATASETS[name](data_dir, batch_size)