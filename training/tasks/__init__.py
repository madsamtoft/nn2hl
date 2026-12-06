from dataclasses import dataclass
from pathlib import Path
from typing import Protocol

import torch
from torch import nn
from torch.utils.data import DataLoader


@dataclass
class Network:
    name: str
    module: nn.Module
    example_input: torch.Tensor
    export: bool = True


@dataclass
class RunSettings:
    device: torch.device
    epochs: int
    learning_rate: float
    output_dir: Path
    max_batches: int | None = None


class Task(Protocol):
    def networks(self, model: nn.Module, name: str, example_input: torch.Tensor) -> dict[str, Network]: ...
    def train(self, networks: dict[str, Network], loader: DataLoader, settings: RunSettings) -> None: ...


def get_task(name: str) -> Task:
    from .standard import StandardTask
    from .gan import GANTask

    tasks = {
        "classification": lambda: StandardTask("classification"),
        "probability_classification": lambda: StandardTask("probability_classification"),
        "denoising": lambda: StandardTask("denoising"),
        "gan": GANTask,
        "regression": lambda: StandardTask("regression"),
    }
    if name not in tasks:
        raise ValueError(f"Unsupported training task '{name}'")
    return tasks[name]()
