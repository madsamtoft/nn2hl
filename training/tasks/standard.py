import torch
from torch import nn
from . import Network


class ProbabilityNLLLoss(nn.Module):
    """Negative log-likelihood for models that already return probabilities."""

    def forward(self, probabilities, targets):
        log_probabilities = probabilities.clamp_min(1e-8).log()
        return nn.functional.nll_loss(log_probabilities, targets)


def get_criterion(task):
    if task == "classification":
        return nn.CrossEntropyLoss()

    if task == "probability_classification":
        return ProbabilityNLLLoss()

    if task in ("denoising", "regression"):
        return nn.MSELoss()

    raise ValueError(
        f"Unsupported task '{task}'"
    )

def prepare_batch(task, inputs, labels, device):
    inputs = inputs.to(device)

    if task in {"classification", "probability_classification", "regression"}:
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

def train(model, loader, device, epochs, learning_rate, task, max_batches=None):
    model.to(device)
    model.train()

    optimizer = torch.optim.Adam(
        model.parameters(),
        lr=learning_rate,
    )

    criterion = get_criterion(task)

    for epoch in range(epochs):
        total_loss = 0.0

        batches = 0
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

            batches += 1
            if max_batches is not None and batches >= max_batches:
                break

        average_loss = total_loss / batches

        print(
            f"Epoch {epoch + 1}/{epochs} "
            f"loss={average_loss:.4f}"
        )




class StandardTask:
    def __init__(self, task):
        self.task = task

    def networks(self, model, name, example_input):
        return {"model": Network(name, model, example_input)}

    def train(self, networks, loader, settings):
        train(networks["model"].module, loader, settings.device, settings.epochs,
              settings.learning_rate, self.task, settings.max_batches)
