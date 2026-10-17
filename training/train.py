import argparse
import math
from pathlib import Path

import torch
from torch.utils.data import DataLoader

from .models import get_model, model_names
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

def parse_args(argv=None):
    parser = argparse.ArgumentParser()

    parser.add_argument("--model", required=True, choices=model_names())
    parser.add_argument("--dataset", required=True, choices=DATASETS)

    parser.add_argument("--batch-size", type=positive_int, default=64)
    parser.add_argument("--epochs", type=positive_int, default=5)
    parser.add_argument("--learning-rate", type=float, default=1e-3)
    parser.add_argument("--device", choices=("auto", "cpu", "cuda"), default="auto")

    parser.add_argument("--max-batches", type=positive_int,
                        help="Limit batches per epoch for a smoke test")
    parser.add_argument("--output-dir", type=Path,
                        help="Artifact directory (default: artifacts)")
    args = parser.parse_args(argv)
    if not math.isfinite(args.learning_rate) or args.learning_rate <= 0:
        parser.error("--learning-rate must be positive and finite")
    return args

def get_device(choice="auto"):
    if choice == "cuda" and not torch.cuda.is_available():
        raise RuntimeError("CUDA requested but unavailable to PyTorch")
    return torch.device("cuda" if choice == "cuda" or
                        (choice == "auto" and torch.cuda.is_available()) else "cpu")


def prepare_networks(networks, device):
    for network in networks.values():
        network.module = prepare_qat(network.module, network.example_input)
        network.module.to(device)


def export_networks(model_name, networks, output_dir):
    for network in networks.values():
        if network.export:
            save_artifacts(network.module, network.example_input, output_dir, network.name)
    return write_manifest(model_name, networks, output_dir, ARTIFACT_DIR)


def run(args):
    device = get_device(args.device)
    model = get_model(args.model, args.dataset)
    task = get_task(getattr(model, "task", None))
    dataset, example_input = get_dataset(args.dataset, DATA_DIR)
    networks = task.networks(model, args.model, example_input)
    output_dir = args.output_dir or ARTIFACT_DIR
    output_dir.mkdir(parents=True, exist_ok=True)
    print(f"Model: {args.model}; Dataset: {args.dataset}; Task: {model.task}")
    print(f"Device: {device}; QAT: enabled")
    loader = DataLoader(dataset, batch_size=args.batch_size, shuffle=True,
                        pin_memory=device.type == "cuda")
    prepare_networks(networks, device)
    settings = RunSettings(device, args.epochs, args.learning_rate,
                           output_dir, args.max_batches)
    task.train(networks, loader, settings)
    return export_networks(args.model, networks, output_dir)


def main(argv=None):
    run(parse_args(argv))


if __name__ == "__main__":
    main()
