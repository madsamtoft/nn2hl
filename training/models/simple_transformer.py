import torch
from torch import nn


class SingleHeadEncoder(nn.Module):
    """Post-norm encoder exposing attention projections and arithmetic to FX QAT.

    Equivalent to TransformerEncoderLayer with one head, ReLU and dropout=0.
    """

    def __init__(self, d_model=16, dim_feedforward=32):
        super().__init__()
        self.query = nn.Linear(d_model, d_model)
        self.key = nn.Linear(d_model, d_model)
        self.value = nn.Linear(d_model, d_model)
        self.out_proj = nn.Linear(d_model, d_model)
        self.norm1 = nn.LayerNorm(d_model)
        self.norm2 = nn.LayerNorm(d_model)
        self.linear1 = nn.Linear(d_model, dim_feedforward)
        self.linear2 = nn.Linear(dim_feedforward, d_model)
        self.attention_scale = d_model ** -0.5

    def forward(self, x):
        scores = torch.matmul(self.query(x), self.key(x).transpose(-2, -1))
        probabilities = torch.softmax(scores * self.attention_scale, dim=-1)
        attended = torch.matmul(probabilities, self.value(x))
        x = self.norm1(x + self.out_proj(attended))
        return self.norm2(x + self.linear2(torch.relu(self.linear1(x))))


class SimpleTransformer(nn.Module):
    task = "classification"

    def __init__(self):
        super().__init__()
        self.embedding = nn.Linear(28, 16)
        self.encoder = SingleHeadEncoder(d_model=16, dim_feedforward=32)
        self.classifier = nn.Linear(28 * 16, 10)

    def forward(self, x):
        rows = x.reshape(x.shape[0], 28, 28)
        tokens = self.embedding(rows)
        encoded = self.encoder(tokens)
        return self.classifier(torch.flatten(encoded, 1))