import argparse
from pathlib import Path

import torch
from torch import nn

from models import get_model
from datasets import get_dataset


ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
ARTIFACT_DIR = ROOT / "artifacts"


def parse_args():
    parser = argparse.ArgumentParser()

    parser.add_argument("--model", required=True)
    parser.add_argument("--dataset", required=True)

    parser.add_argument("--batch-size", type=int, default=64)
    parser.add_argument("--epochs", type=int, default=5)
    parser.add_argument("--learning-rate", type=float, default=1e-3)

    return parser.parse_args()


def get_device():
    if torch.backends.mps.is_available():
        return torch.device("mps")

    if torch.cuda.is_available():
        return torch.device("cuda")

    return torch.device("cpu")


def train(model, loader, optimizer, loss_fn, device):
    model.train()

    for images, labels in loader:
        images = images.to(device)
        labels = labels.to(device)

        optimizer.zero_grad()

        outputs = model(images)
        loss = loss_fn(outputs, labels)

        loss.backward()
        optimizer.step()


def test(model, loader, device):
    model.eval()

    correct = 0
    total = 0

    with torch.no_grad():
        for images, labels in loader:
            images = images.to(device)
            labels = labels.to(device)

            outputs = model(images)
            predictions = outputs.argmax(dim=1)

            correct += (predictions == labels).sum().item()
            total += labels.size(0)

    return correct / total


def main():
    args = parse_args()

    device = get_device()

    print(f"Model:   {args.model}")
    print(f"Dataset: {args.dataset}")
    print(f"Device:  {device}")

    train_loader, test_loader = get_dataset(
        args.dataset,
        DATA_DIR,
        args.batch_size,
    )

    model = get_model(args.model).to(device)

    loss_fn = nn.CrossEntropyLoss()

    optimizer = torch.optim.Adam(
        model.parameters(),
        lr=args.learning_rate,
    )

    for epoch in range(args.epochs):
        train(
            model,
            train_loader,
            optimizer,
            loss_fn,
            device,
        )

        accuracy = test(
            model,
            test_loader,
            device,
        )

        print(
            f"Epoch {epoch + 1}/{args.epochs} "
            f"- accuracy: {accuracy * 100:.2f}%"
        )

    ARTIFACT_DIR.mkdir(parents=True, exist_ok=True)

    model = model.cpu()
    model.eval()

    #
    # Use a real input from the dataset instead of
    # hardcoding MNIST dimensions here.
    #
    example_input, _ = next(iter(test_loader))
    example_input = example_input[:1]

    onnx_program = torch.onnx.export(
        model,
        (example_input,),
        input_names=["input"],
        output_names=["output"],
        dynamo=True,
    )

    onnx_path = ARTIFACT_DIR / f"{args.model}.onnx"

    onnx_program.save(onnx_path)

    print(f"Saved ONNX model to {onnx_path}")


if __name__ == "__main__":
    main()