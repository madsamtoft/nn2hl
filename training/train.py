import argparse
from pathlib import Path

import torch
from torch import nn
from torch.utils.data import DataLoader

from torch.ao.quantization import (
    QConfig,
    QConfigMapping,
    FakeQuantize,
    MovingAverageMinMaxObserver,
    disable_observer,
)

from torch.ao.quantization.backend_config import (
    get_qnnpack_backend_config,
)

from torch.ao.quantization.quantize_fx import prepare_qat_fx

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

    parser.add_argument(
        "--qat",
        action="store_true",
        help="Enable INT8 quantization-aware training",
    )

    return parser.parse_args()


def get_device(qat=False):
    if qat:
        return torch.device("cpu")

    if torch.backends.mps.is_available():
        return torch.device("mps")

    if torch.cuda.is_available():
        return torch.device("cuda")

    return torch.device("cpu")


def get_qat_qconfig():
    activation = FakeQuantize.with_args(
        observer=MovingAverageMinMaxObserver,
        quant_min=-128,
        quant_max=127,
        dtype=torch.qint8,
        qscheme=torch.per_tensor_symmetric,
        reduce_range=False,
        eps=2**-12,
    )

    weight = FakeQuantize.with_args(
        observer=MovingAverageMinMaxObserver,
        quant_min=-128,
        quant_max=127,
        dtype=torch.qint8,
        qscheme=torch.per_tensor_symmetric,
        reduce_range=False,
        eps=2**-12,
    )

    return QConfig(
        activation=activation,
        weight=weight,
    )


def prepare_qat(model, example_input):
    torch.backends.quantized.engine = "qnnpack"

    model.train()

    qconfig_mapping = (
        QConfigMapping()
        .set_global(get_qat_qconfig())
    )

    backend_config = get_qnnpack_backend_config()

    return prepare_qat_fx(
        model,
        qconfig_mapping,
        (example_input.cpu(),),
        backend_config=backend_config,
    )


def get_criterion(task):
    if task == "classification":
        return nn.CrossEntropyLoss()

    if task == "denoising":
        return nn.MSELoss()

    raise ValueError(
        f"Unsupported task '{task}'"
    )


def prepare_batch(task, inputs, labels, device):
    inputs = inputs.to(device)

    if task == "classification":
        targets = labels.to(device)

        return inputs, targets

    if task == "denoising":
        targets = inputs

        noise = torch.randn_like(inputs) * 0.25

        noisy_inputs = torch.clamp(
            inputs + noise,
            0.0,
            1.0,
            )

        return noisy_inputs, targets

    raise ValueError(
        f"Unsupported task '{task}'"
    )


def train(
        model,
        loader,
        device,
        epochs,
        learning_rate,
        task,
):
    model.to(device)
    model.train()

    optimizer = torch.optim.Adam(
        model.parameters(),
        lr=learning_rate,
    )

    criterion = get_criterion(task)

    for epoch in range(epochs):
        total_loss = 0.0

        for inputs, labels in loader:
            inputs, targets = prepare_batch(
                task,
                inputs,
                labels,
                device,
            )

            optimizer.zero_grad()

            outputs = model(inputs)

            loss = criterion(
                outputs,
                targets,
            )

            loss.backward()
            optimizer.step()

            total_loss += loss.item()

        average_loss = total_loss / len(loader)

        print(
            f"Epoch {epoch + 1}/{epochs} "
            f"loss={average_loss:.4f}"
        )


def export_onnx(model, example_input, path, qat=False):
    model = model.cpu()
    model.eval()

    example_input = example_input.cpu()

    if qat:
        # Freeze the quantization parameters determined during QAT.
        # Fake quantization itself remains enabled.
        model.apply(disable_observer)

    torch.onnx.export(
        model,
        (example_input,),
        path,
        input_names=["input"],
        output_names=["output"],
        opset_version=17,

        # torch.export/dynamo currently has problems tracing
        # torch.ao FakeQuantize modules.
        dynamo=not qat,

        external_data=False,
    )


def main():
    args = parse_args()

    ARTIFACT_DIR.mkdir(
        parents=True,
        exist_ok=True,
    )

    device = get_device(args.qat)

    print(f"Model:   {args.model}")
    print(f"Dataset: {args.dataset}")
    print(f"Device:  {device}")
    print(f"QAT:     {args.qat}")

    train_dataset, example_input = get_dataset(
        args.dataset,
        DATA_DIR,
    )

    loader = DataLoader(
        train_dataset,
        batch_size=args.batch_size,
        shuffle=True,
    )

    model = get_model(args.model)

    if not hasattr(model, "task"):
        raise ValueError(
            f"Model '{args.model}' does not define a task"
        )

    task = model.task

    print(f"Task:    {task}")

    if args.qat:
        print("Preparing model for QAT")

        model = prepare_qat(
            model,
            example_input,
        )

    train(
        model,
        loader,
        device,
        args.epochs,
        args.learning_rate,
        task,
    )

    if args.qat:
        weights_path = ARTIFACT_DIR / f"{args.model}_qat.pt"
        onnx_path = ARTIFACT_DIR / f"{args.model}_int8.onnx"
    else:
        weights_path = ARTIFACT_DIR / f"{args.model}.pt"
        onnx_path = ARTIFACT_DIR / f"{args.model}.onnx"

    torch.save(
        model.state_dict(),
        weights_path,
    )

    export_onnx(
        model,
        example_input,
        onnx_path,
        qat=args.qat,
    )

    print(f"Saved weights: {weights_path}")
    print(f"Saved ONNX:    {onnx_path}")


if __name__ == "__main__":
    main()