import torch
from torch import nn
from ..models.gan import GAN
from . import Network


def normalize_images(images):
    return images * 2 - 1


def train_gan(networks, loader, device, epochs, learning_rate, output_dir, max_batches=None, qat=False):
    generator = networks["generator"].module.to(device)
    discriminator = networks["discriminator"].module.to(device)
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
            real_images = normalize_images(real_images.to(device))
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
            if max_batches is not None and batches >= max_batches:
                break

        print(f"Epoch {epoch + 1}/{epochs}: generator={total_g / batches:.4f}, discriminator={total_d / batches:.4f}", flush=True)
        torch.save({
            "epoch": epoch + 1,
            "qat": qat,
            "generator": generator.state_dict(),
            "discriminator": discriminator.state_dict(),
            "optimizer_g": optimizer_g.state_dict(),
            "optimizer_d": optimizer_d.state_dict(),
        }, output_dir / "gan_checkpoint.pt")

    print(f"Saved checkpoint: {output_dir / 'gan_checkpoint.pt'}")


class GANTask:
    artifact_subdir = "gan"

    def networks(self, model, name, example_input):
        if not isinstance(model, GAN):
            raise ValueError("GAN training requires both networks; use --model gan --dataset mnist")
        return {
            "generator": Network("gan_generator", model.generator, torch.zeros(1, 100)),
            "discriminator": Network("gan_discriminator", model.discriminator, example_input, export=False),
        }

    def train(self, networks, loader, settings):
        train_gan(networks, loader, settings.device, settings.epochs,
                  settings.learning_rate, settings.output_dir, settings.max_batches, settings.qat)
