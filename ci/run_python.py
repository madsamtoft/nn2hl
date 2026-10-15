"""Discover every Python test module, rejecting empty modules and skipped tests."""
from pathlib import Path
import sys
import unittest


def main():
    suite = unittest.TestSuite()
    files = sorted(p for root in ("tests", "verification") for p in Path(root).rglob("test_*.py"))
    if not files:
        raise RuntimeError("No Python test modules found")
    for path in files:
        selected = unittest.defaultTestLoader.discover(str(path.parent), pattern=path.name)
        if not selected.countTestCases():
            raise RuntimeError(f"Empty Python test module: {path}")
        suite.addTests(selected)
    print(f"Discovered {len(files)} Python modules, {suite.countTestCases()} cases", flush=True)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    return 0 if result.wasSuccessful() and not (result.skipped or result.expectedFailures) else 1


if __name__ == "__main__":
    sys.exit(main())
