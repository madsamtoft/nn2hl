"""Shared immutable lookup state passed to operator extractors."""

from dataclasses import dataclass


@dataclass(frozen=True)
class ExtractionContext:
    model: object
    producers: dict
    consumers: dict
    quantization: dict
    parameters: dict
