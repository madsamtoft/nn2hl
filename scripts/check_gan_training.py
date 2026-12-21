"""Compare the generator's learning signal with and without discriminator logit clipping."""
import argparse
import io
from pathlib import Path
import sys
import zipfile

import torch
from torch.nn import functional as F

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from training.models.gan import Generator, Discriminator
from training.quantization import prepare_qat


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path, help="gan_checkpoint.pt or the saved artifacts.zip")
    args = parser.parse_args()
    source = args.checkpoint
    if source.suffix.lower() == ".zip":
        with zipfile.ZipFile(source) as archive:
            source = io.BytesIO(archive.read("artifacts/gan_checkpoint.pt"))
    checkpoint = torch.load(source, map_location="cpu", weights_only=True)
    torch.manual_seed(74)
    generator = prepare_qat(Generator(), torch.zeros(1, 100))
    discriminator = prepare_qat(Discriminator(), torch.zeros(1, 1, 28, 28))
    for model, key in [(generator, "generator"), (discriminator, "discriminator")]:
        model.load_state_dict(checkpoint[key])
        model.eval().apply(torch.ao.quantization.disable_observer)
    sigmoid = next(n for n in discriminator.graph.nodes if n.target == "sigmoid")
    logit_quantizer = discriminator.get_submodule(sigmoid.args[0].target)
    images = generator(torch.randn(128, 100)).detach().requires_grad_()
    print(f"Checkpoint epoch {checkpoint['epoch']}")
    for label in ("Original", "Logit fake quantization disabled"):
        if label != "Original":
            logit_quantizer.disable_fake_quant()
        scores = discriminator(images)
        loss = F.binary_cross_entropy(scores, torch.ones_like(scores))
        gradient, = torch.autograd.grad(loss, images)
        count = gradient.flatten(1).ne(0).any(1).sum().item()
        print(f"{label}: {count}/{len(images)} images received a nonzero gradient")


if __name__ == "__main__":
    main()
