"""Measure CI simulator storage and retire outputs after completed fixtures/suites."""
import argparse
from collections import defaultdict
import json
import os
from pathlib import Path
import shutil
import stat
import sys
import time


# Reviewed simulator output locations, not target/, fixtures or tool caches.
# SimulationBackendSpec uses an explicit target outside ChiselTest's default.
SIMULATION_ROOTS = (Path("test_run_dir"), Path("build/simulator-regression"))


def snapshot():
    capacity = os.statvfs(".")
    categories = defaultdict(lambda: {"bytes": 0, "files": 0})
    directories = defaultdict(int)
    for root in SIMULATION_ROOTS:
        if root.resolve() != root.absolute():
            raise RuntimeError(f"Refusing symlinked simulator output: {root}")
        for directory, children, files in os.walk(root, followlinks=False):
            children[:] = [name for name in children if not (Path(directory) / name).is_symlink()]
            for name in files:
                path = Path(directory) / name
                try:
                    info = path.lstat()
                except FileNotFoundError:  # A build can replace its own output during sampling.
                    continue
                if not stat.S_ISREG(info.st_mode):
                    continue
                suffix = path.suffix
                if suffix in (".gch", ".pch"):
                    category = "pch"
                elif suffix == ".o":
                    category = "objects"
                elif suffix in (".a", ".so", ".dylib") or (
                        path.parent.name == "verilated" and info.st_mode & stat.S_IXUSR):
                    category = "simulator_libraries"
                elif suffix in (".cpp", ".h"):
                    category = "cpp"
                elif suffix in (".fir", ".sv", ".v"):
                    category = "rtl_firrtl"
                elif suffix in (".vcd", ".fst"):
                    category = "waveforms"
                else:
                    category = "other"
                # Allocated blocks measure disk pressure, including sparse files.
                size = info.st_blocks * 512
                categories[category]["bytes"] += size
                categories[category]["files"] += 1
                parts = path.relative_to(root).parts
                group = root / parts[0] if len(parts) > 1 else root
                directories[str(group)] += size
    return {
        "time": time.time(),
        "disk_available_bytes": capacity.f_bavail * capacity.f_frsize,
        "disk_total_bytes": capacity.f_blocks * capacity.f_frsize,
        "inodes_available": capacity.f_favail,
        "inodes_total": capacity.f_files,
        "simulation_bytes": sum(value["bytes"] for value in categories.values()),
        "categories": dict(categories),
        "largest_directories": sorted(directories.items(), key=lambda item: item[1], reverse=True)[:10],
    }


def report(destination, label, *, quiet=False):
    measurement = {"label": label, **snapshot()}
    if not quiet:
        mib = 1024 ** 2
        print(f"Disk [{label}]: available={measurement['disk_available_bytes'] / mib:.1f} MiB; "
              f"inodes available={measurement['inodes_available']}/{measurement['inodes_total']}; "
              f"simulation={measurement['simulation_bytes'] / mib:.1f} MiB", flush=True)
        print("  Categories (MiB): " + ", ".join(
            f"{name}={value['bytes'] / mib:.1f}" for name, value in measurement["categories"].items()), flush=True)
        for path, size in measurement["largest_directories"]:
            print(f"  {size / mib:.1f} MiB {path}", flush=True)
    try:
        destination.mkdir(parents=True, exist_ok=True)
        with (destination / "disk-usage.jsonl").open("a") as stream:
            stream.write(json.dumps(measurement) + "\n")
    except OSError as error:
        # Console diagnostics must survive the disk-full condition they diagnose,
        # and must not replace the original failing test's exit status.
        print(f"Could not persist disk diagnostics: {error}", file=sys.stderr, flush=True)
    return measurement


def cleanup():
    # Called by an sbt task AFTER testOnly returned successfully, so the forked
    # test JVM (and its compilers/JNA libraries) has exited. Never call on a timer.
    for root in SIMULATION_ROOTS:
        if root.resolve() != root.absolute():
            raise RuntimeError(f"Refusing symlinked simulator output: {root}")
    for root in SIMULATION_ROOTS:
        if root.exists():
            shutil.rmtree(root)


def prune_build_bulk(directory):
    """Retain reproduction/diagnostic files, releasing rebuildable native bulk."""
    if directory.resolve() != directory.absolute():
        raise RuntimeError(f"Refusing symlinked simulator output: {directory}")
    for parent, children, files in os.walk(directory, followlinks=False):
        children[:] = [name for name in children if not (Path(parent) / name).is_symlink()]
        for name in files:
            path = Path(parent) / name
            if path.suffix in (".gch", ".pch", ".o", ".a"):
                path.unlink()


def complete_failed_run(destination, *, retain_all=False):
    """Only called after sbt exits with failure, never on interruption/a timer."""
    reports = Path("target/test-reports")
    report(destination, "failed run: before cleanup")
    try:
        if reports.exists():
            shutil.copytree(reports, destination / "reports", dirs_exist_ok=True)
    finally:
        # Disk exhaustion may prevent archiving; the originals stay in target/.
        if not retain_all:
            for root in SIMULATION_ROOTS:
                prune_build_bulk(root)
        report(destination, "failed run: artifacts retained" if retain_all else "failed run: after bulk cleanup")


def require_empty_outputs():
    # An earlier failed run may contain evidence. Do not sweep it into the first
    # successful suite's cleanup; callers can move it aside before retrying.
    for root in SIMULATION_ROOTS:
        if root.resolve() != root.absolute() or (root.exists() and any(root.iterdir())):
            raise RuntimeError(f"Existing simulator output at {root}; move it aside before running CI")


def complete_suite(suite, destination, model_nodes=None):
    from ci.run_scala import check_reports

    reports = Path("target/test-reports")
    # Even a successful sbt exit must produce a complete, nonempty suite report.
    check_reports(reports, [suite], model_nodes)
    shutil.copytree(reports, destination / "reports", dirs_exist_ok=True)
    report(destination, f"{suite}: before cleanup")
    cleanup()
    # Keep the directory itself: sbt's JUnit listener is shared by queued tasks.
    for path in reports.glob("TEST-*.xml"):
        path.unlink()
    report(destination, f"{suite}: after cleanup")


def complete_test(directory, destination, status):
    """Called only after an opted-in serial ScalaTest fixture has unwound.

    Passed fixtures release their default target; failed fixtures keep all
    diagnostics except reproducible PCH/object/archive bulk. Never sweep peers.
    """
    root = Path("test_run_dir").absolute()
    directory = directory.absolute()
    if (directory.parent != root or directory.resolve() != directory
            or root.resolve() != root):
        raise RuntimeError(f"Refusing non-default or symlinked test target: {directory}")
    if status not in ("passed", "failed"):
        raise ValueError(f"Unknown fixture status: {status}")
    label = f"{directory.name}: {status}"
    report(destination, label + " before cleanup", quiet=True)
    if directory.exists():
        if status == "passed":
            shutil.rmtree(directory)
        else:
            prune_build_bulk(directory)
    report(destination, label + " after cleanup", quiet=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    completion = actions.add_parser("complete")
    completion.add_argument("suite")
    completion.add_argument("destination", type=Path)
    completion.add_argument("--model-nodes", type=int)
    diagnostics = actions.add_parser("report")
    diagnostics.add_argument("destination", type=Path)
    fixture = actions.add_parser("complete-test")
    fixture.add_argument("directory", type=Path)
    fixture.add_argument("destination", type=Path)
    fixture.add_argument("status", choices=("passed", "failed"))
    args = parser.parse_args()
    if args.action == "complete":
        complete_suite(args.suite, args.destination, args.model_nodes)
    elif args.action == "complete-test":
        complete_test(args.directory, args.destination, args.status)
    else:
        report(args.destination, "workflow final")
