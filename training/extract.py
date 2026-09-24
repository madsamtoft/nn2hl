"""Backward-compatible entry point; new code lives in the sibling extract package."""

from extract import *  # noqa: F401,F403
from extract import __all__
from extract.cli import main


if __name__ == "__main__":
    main()
