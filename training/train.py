import argparse
from pathlib import Path

import torch
from torch import nn
from torch.ao.quantization import get_default_qat_qconfig_mapping
from torch.ao.quantization.quantize_fx import (
    prepare_qat_fx,
    convert_fx,
)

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

def create_export_model(model_name, trained_model):
    export_model = get_model(model_name).cpu()

    trained_state = trained_model.state_dict()
    export_state = export_model.state_dict()

    for name in export_state:
        if name not in trained_state:
            raise RuntimeError(
                f"Could not find trained parameter '{name}' "
                "in QAT model"
            )

        if export_state[name].shape != trained_state[name].shape:
            raise RuntimeError(
                f"Shape mismatch for '{name}': "
                f"{export_state[name].shape} != "
                f"{trained_state[name].shape}"
            )

        export_state[name] = (
            trained_state[name]
            .detach()
            .cpu()
        )

    export_model.load_state_dict(export_state)

    export_model.eval()

    return export_model

def main():
    args = parse_args()

    device = torch.device("cpu")

    print(f"Model:   {args.model}")
    print(f"Dataset: {args.dataset}")
    print(f"Device:  {device}")

    train_loader, test_loader = get_dataset(
        args.dataset,
        DATA_DIR,
        args.batch_size,
    )

    model = get_model(args.model)

    # Run quantization
    backend = "qnnpack"

    print(
        f"Supported quantized engines: "
        f"{torch.backends.quantized.supported_engines}"
    )

    if backend not in torch.backends.quantized.supported_engines:
        raise RuntimeError(
            f"Quantized backend '{backend}' is not supported "
            f"by this PyTorch installation."
        )

    torch.backends.quantized.engine = backend

    print(
        f"Quantized backend: "
        f"{torch.backends.quantized.engine}"
    )

    example_input, _ = next(iter(train_loader))
    example_input = example_input[:1]

    qconfig_mapping = get_default_qat_qconfig_mapping(
        backend
    )

    model.train()

    model = prepare_qat_fx(
        model,
        qconfig_mapping,
        (example_input,),
    )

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

    # Copy QAT-trained weights into a clean model.
    export_model = create_export_model(
        args.model,
        model,
    )

    # convert the QAT model for reference testing.
    quantized_model = convert_fx(model)

    quantized_accuracy = test(
        quantized_model,
        test_loader,
        torch.device("cpu"),
    )

    print(
        f"Quantized accuracy: "
        f"{quantized_accuracy * 100:.2f}%"
    )

    # Get input shape from dataset.
    example_input, _ = next(iter(test_loader))
    example_input = example_input[:1]

    # Export the CLEAN model to ONNX.
    onnx_program = torch.onnx.export(
        export_model,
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