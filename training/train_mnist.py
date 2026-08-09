from pathlib import Path

import torch
from torch import nn
from torch.utils.data import DataLoader
from torchvision import datasets, transforms

from model import SimpleMNIST


BATCH_SIZE = 64
EPOCHS = 5
LEARNING_RATE = 1e-3

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "data"
ARTIFACT_DIR = ROOT / "artifacts"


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
    device = (
        torch.device("mps")
        if torch.backends.mps.is_available()
        else torch.device("cuda")
        if torch.cuda.is_available()
        else torch.device("cpu")
    )

    print(f"Using device: {device}")

    transform = transforms.ToTensor()

    train_dataset = datasets.MNIST(
        root=DATA_DIR,
        train=True,
        download=True,
        transform=transform,
    )

    test_dataset = datasets.MNIST(
        root=DATA_DIR,
        train=False,
        download=True,
        transform=transform,
    )

    train_loader = DataLoader(
        train_dataset,
        batch_size=BATCH_SIZE,
        shuffle=True,
    )

    test_loader = DataLoader(
        test_dataset,
        batch_size=BATCH_SIZE,
        shuffle=False,
    )

    model = SimpleMNIST().to(device)

    loss_fn = nn.CrossEntropyLoss()

    optimizer = torch.optim.Adam(
        model.parameters(),
        lr=LEARNING_RATE,
    )

    # Train model
    for epoch in range(EPOCHS):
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
            f"Epoch {epoch + 1}/{EPOCHS} "
            f"- accuracy: {accuracy * 100:.2f}%"
        )

    ARTIFACT_DIR.mkdir(parents=True, exist_ok=True)

    # Optional: save PyTorch weights
    pytorch_path = ARTIFACT_DIR / "mnist.pt"

    torch.save(
        model.state_dict(),
        pytorch_path,
    )

    print(f"Saved PyTorch model to {pytorch_path}")

    # Export trained model to ONNX
    model = model.cpu()
    model.eval()

    example_input = torch.randn(1, 1, 28, 28)

    onnx_program = torch.onnx.export(
        model,
        (example_input,),
        input_names=["input"],
        output_names=["output"],
        dynamo=True,
    )

    onnx_path = ARTIFACT_DIR / "mnist.onnx"
    onnx_program.save(onnx_path)

    print(f"Saved ONNX model to {onnx_path}")


if __name__ == "__main__":
    main()