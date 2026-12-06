"""UCI SMS Spam Collection and the character encoding shared with inference."""

from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.request import urlopen
from zipfile import ZipFile

import torch
from torch.utils.data import Dataset

URL = "https://archive.ics.uci.edu/static/public/228/sms+spam+collection.zip"
MAX_LENGTH = 160
VOCAB_SIZE = 128
LABELS = {"ham": 0, "spam": 1}


def encode_sms(message):
    codes = message[:MAX_LENGTH].encode("ascii", errors="replace")
    encoded = torch.zeros(VOCAB_SIZE, 1, MAX_LENGTH, dtype=torch.float32)
    encoded[torch.tensor(list(codes), dtype=torch.long), 0, torch.arange(len(codes))] = 1
    return encoded


class SMSSpamDataset(Dataset):
    def __init__(self, path):
        self.samples = []
        with path.open(encoding="utf-8") as source:
            for number, line in enumerate(source, 1):
                label, separator, message = line.rstrip("\r\n").partition("\t")
                if not separator or label not in LABELS:
                    raise ValueError(f"Invalid SMS label or missing tab at {path}:{number}")
                self.samples.append((message, LABELS[label]))

    def __len__(self):
        return len(self.samples)

    def __getitem__(self, index):
        message, label = self.samples[index]
        return encode_sms(message), torch.tensor(label, dtype=torch.long)


def get_sms_spam(data_dir):
    path = Path(data_dir) / "sms_spam" / "SMSSpamCollection"
    if not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True)
        with urlopen(URL, timeout=60) as response, ZipFile(BytesIO(response.read())) as archive:
            corpus = archive.read(path.name)
        with TemporaryDirectory(dir=path.parent) as temporary:
            staged = Path(temporary) / path.name
            staged.write_bytes(corpus)
            staged.replace(path)
    return SMSSpamDataset(path), encode_sms("").unsqueeze(0)
