import argparse
from pathlib import Path

import torch
from torch import nn
from torch.utils.data import DataLoader

from datasets import get_dataset
from models import GANGenerator, GANDiscriminator

ROOT = Path(__file__).resolve().parent.parent


def positive_int(value):
    value = int(value)
    if value <= 0:
        raise argparse.ArgumentTypeError("Must be positive")
    return value


def main():
    parser = argparse.ArgumentParser(description="Train a GAN on MNIST")
    parser.add_argument("--epochs", type=positive_int, default=5)
    parser.add_argument("--batch-size", type=positive_int, default=64)
    parser.add_argument("--learning-rate", type=float, default=1e-3)
    parser.add_argument("--max-batches", type=positive_int, help="Limit batches per epoch for a smoke test")
    parser.add_argument("--output-dir", type=Path, default=ROOT / "artifacts" / "gan")
    args = parser.parse_args()
    if args.learning_rate <= 0:
        parser.error("--learning-rate must be positive")

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    learning_rate = args.learning_rate
    epochs = args.epochs
    dataset, _ = get_dataset("gan", ROOT / "data")
    loader = DataLoader(dataset, batch_size=args.batch_size, shuffle=True)
    output_dir = args.output_dir
    output_dir.mkdir(parents=True, exist_ok=True)
    print(f"Device: {device}; training images: {len(dataset)}", flush=True)

    generator = GANGenerator().to(device)
    discriminator = GANDiscriminator().to(device)

    criterion = nn.BCELoss()

    optimizer_g = torch.optim.Adam(generator.parameters(), lr=learning_rate)
    optimizer_d = torch.optim.Adam(discriminator.parameters(), lr=learning_rate)

    generator.train()
    discriminator.train()

    for epoch in range(epochs):
        total_g = 0.0
        total_d = 0.0
        batches = 0
        for real_images, _ in loader:
            real_images = real_images.to(device)
            batch_size = real_images.size(0)

            real_targets = torch.ones(batch_size, 1, device=device)
            fake_targets = torch.zeros(batch_size, 1, device=device)

            # 1. Train discriminator: real → 1, generated → 0.
            optimizer_d.zero_grad()

            noise = torch.randn(batch_size, 100, device=device)
            fake_images = generator(noise)

            loss_d = (
                criterion(discriminator(real_images), real_targets)
                + criterion(discriminator(fake_images.detach()), fake_targets)
            )

            loss_d.backward()
            optimizer_d.step()

            # 2. Train generator: generated images should be classified as real.
            for parameter in discriminator.parameters():
                parameter.requires_grad_(False)

            optimizer_g.zero_grad()

            loss_g = criterion(discriminator(fake_images), real_targets)
            loss_g.backward()
            optimizer_g.step()

            for parameter in discriminator.parameters():
                parameter.requires_grad_(True)
            total_g += loss_g.item()
            total_d += loss_d.item()
            batches += 1
            if args.max_batches is not None and batches >= args.max_batches:
                break

        print(f"Epoch {epoch + 1}/{epochs}: generator={total_g / batches:.4f}, discriminator={total_d / batches:.4f}", flush=True)
        torch.save({
            "epoch": epoch + 1,
            "generator": generator.state_dict(),
            "discriminator": discriminator.state_dict(),
            "optimizer_g": optimizer_g.state_dict(),
            "optimizer_d": optimizer_d.state_dict(),
        }, output_dir / "gan_checkpoint.pt")

    print(f"Saved checkpoint: {output_dir / 'gan_checkpoint.pt'}")


if __name__ == "__main__":
    main()
