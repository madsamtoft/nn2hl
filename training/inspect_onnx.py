"""Backward-compatible entry point for :mod:`extract.inspect`."""

from extract.inspect import *  # noqa: F401,F403
from extract.inspect import main


if __name__ == "__main__":
    main()
