import argparse
import math
from pathlib import Path

import torch
from torch.utils.data import DataLoader

from .models import get_model
from .datasets import DATASETS, get_dataset
from .tasks import RunSettings, get_task
from .quantization import prepare_qat
from .export import save_artifacts, write_manifest

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
ARTIFACT_DIR = ROOT / "artifacts"


def positive_int(value):
    value = int(value)
    if value <= 0:
        raise argparse.ArgumentTypeError("Must be positive")
    return value

def parse_args():
    parser = argparse.ArgumentParser()

    parser.add_argument("--model", required=True)
    parser.add_argument("--dataset", required=True, choices=DATASETS)

    parser.add_argument("--batch-size", type=positive_int, default=64)
    parser.add_argument("--epochs", type=positive_int, default=5)
    parser.add_argument("--learning-rate", type=float, default=1e-3)

    parser.add_argument(
        "--qat",
        action="store_true",
        help="Enable INT8 quantization-aware training",
    )

    parser.add_argument("--max-batches", type=positive_int,
                        help="Limit batches per epoch for a smoke test")
    parser.add_argument("--output-dir", type=Path,
                        help="Artifact directory (default: artifacts)")
    args = parser.parse_args()
    if not math.isfinite(args.learning_rate) or args.learning_rate <= 0:
        parser.error("--learning-rate must be positive and finite")
    return args

def get_device(qat=False):
    if qat:
        return torch.device("cpu")

    if torch.backends.mps.is_available():
        return torch.device("mps")

    if torch.cuda.is_available():
        return torch.device("cuda")

    return torch.device("cpu")


def main():
    args = parse_args()
    model = get_model(args.model)
    required_dataset = getattr(model, 'required_dataset', None)
    if required_dataset is not None and args.dataset != required_dataset:
        raise ValueError(
            f'Model {args.model!r} requires --dataset {required_dataset}; '
            'its training inputs and targets have model-specific shapes'
        )
    task = get_task(getattr(model, "task", None))
    dataset, example_input = get_dataset(args.dataset, DATA_DIR)
    networks = task.networks(model, args.model, example_input)
    output_dir = args.output_dir or ARTIFACT_DIR
    output_dir.mkdir(parents=True, exist_ok=True)
    device = get_device(args.qat)
    print(f"Model: {args.model}; Dataset: {args.dataset}; Task: {model.task}")
    print(f"Device: {device}; QAT: {args.qat}")
    loader = DataLoader(dataset, batch_size=args.batch_size, shuffle=True)
    for network in networks.values():
        if args.qat:
            network.module = prepare_qat(network.module, network.example_input)
        network.module.to(device)
    settings = RunSettings(device, args.epochs, args.learning_rate,
                           output_dir, args.max_batches, args.qat)
    task.train(networks, loader, settings)
    for network in networks.values():
        if not network.export:
            continue
        save_artifacts(network.module, network.example_input, output_dir,
                       network.name, qat=args.qat)
    write_manifest(args.model, networks, output_dir, ARTIFACT_DIR, qat=args.qat)


if __name__ == "__main__":
    main()
