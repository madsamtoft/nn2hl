"""Run reviewed suite groups and reject missing discovery or empty/partial reports."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import threading
import xml.etree.ElementTree as ET

from ci.simulation_artifacts import complete_failed_run, report, require_empty_outputs


def check_discovery(discovered, inventory):
    expected = {suite for group in inventory.values() for suite in group}
    if len(expected) != sum(map(len, inventory.values())):
        raise RuntimeError("Suite inventory contains duplicates")
    if not discovered or set(discovered) != expected:
        raise RuntimeError(f"Scala suite inventory drift: missing={sorted(expected - set(discovered))}; "
                           f"unclassified={sorted(set(discovered) - expected)}")


def select_suites(group, inventory):
    if group == "unit":
        groups = [name for name in inventory if name != "model"]
    elif group == "all":
        groups = list(inventory)
    else:
        groups = [group]
    selected = [suite for name in groups for suite in inventory[name]]
    if not selected:
        raise RuntimeError(f"Empty Scala test selection: {group}")
    return selected


def check_reports(directory, expected, model_nodes=None):
    found = {}
    for path in directory.glob("TEST-*.xml"):
        report = ET.parse(path).getroot()
        name = report.attrib["name"]
        count = int(report.attrib["tests"])
        if name in found or count <= 0:
            raise RuntimeError(f"Duplicate or empty suite report: {name}")
        if any(int(report.attrib.get(key, 0)) for key in ("failures", "errors", "skipped")):
            raise RuntimeError(f"Failed, aborted or skipped tests in {name}")
        if len(report.findall("testcase")) != count:
            raise RuntimeError(f"Incomplete test report: {name}")
        found[name] = count
    if set(found) != set(expected):
        raise RuntimeError(f"Selected suites did not all run: expected={sorted(expected)}, actual={sorted(found)}")
    if model_nodes is not None:
        if "generator.ModelReferenceTest" in found and found["generator.ModelReferenceTest"] != model_nodes:
            raise RuntimeError("Node suite did not verify every expanded model node")
        if "top.ModelTopTest" in found and found["top.ModelTopTest"] != 1:
            raise RuntimeError("Complete-model suite must run the reference and inference-cycle test")
    print(f"Verified {len(found)} suites and {sum(found.values())} tests: {found}", flush=True)
    return found


def run(args, inventory):
    require_empty_outputs()
    selected = select_suites(args.group, inventory)
    print(f"Scala/Chisel group {args.group}: {len(selected)} suites", flush=True)
    for suite in selected:
        print(f"  {suite}", flush=True)
    flags = [f"-Dnn2hl.pipelining={args.pipelining}", "-Dsimulator=verilator", f"-Dparallelism={args.parallelism}", "-Dtests=2", "-Dnn2hl.verify=true",
             "-DrequantizeFractionalBits=32", "-DsoftmaxFractionalBits=24",
             f"-Dmodel={args.model}", f"-DreferenceSource={args.source}"]
    if args.retain_failed_artifacts:
        flags.append("-Dnn2hl.ciRetainFailedArtifacts=true")
    model_nodes = None
    if set(selected) & set(inventory["model"]):
        # Verify existence and provenance before sbt can instantiate any suite.
        from ci.check_references import check_model
        model_nodes = check_model(args.model, args.source)
        flags.append(f"-Dnn2hl.ciModelNodes={model_nodes}")
    if set(selected) - set(inventory["model"]):
        for fixture in ("simple_mnist_int8", "tiny_conv_int8", "shared_conv_int8", "channel_address_int8"):
            path = Path("src/test/resources/models") / fixture / "model.json"
            if not path.is_file():
                raise RuntimeError(f"Missing deterministic fixture: {path}")
    reports = Path("target/test-reports")
    if reports.exists():
        shutil.rmtree(reports)
    destination = Path("build/ci-results") / f"{args.group}-{args.model}-{args.source}-p{args.parallelism}"
    if args.pipelining == "1":
        destination = destination.with_name(destination.name + "-pipeline")
    destination.mkdir(parents=True, exist_ok=True)
    if (destination / "reports").exists():
        shutil.rmtree(destination / "reports")
    (destination / "counts.json").unlink(missing_ok=True)
    (destination / "disk-usage.jsonl").unlink(missing_ok=True)
    report(destination, "start")
    # Compile/discover/check inventory before testing, all in one sbt session.
    # A fresh forked JVM runs each suite. Failure aborts the remaining queue.
    commands = ["ciCheckDiscovery"] + [command for suite in selected
                for command in (f"testOnly {suite}", f"ciCompleteSuite {suite}")]
    stop = threading.Event()

    def sample():
        while not stop.wait(30):
            report(destination, "sample", quiet=True)

    monitor = threading.Thread(target=sample, daemon=True)
    monitor.start()
    try:
        subprocess.run(["sbt", *flags, f"-Dnn2hl.ciPython={sys.executable}",
                        f"-Dnn2hl.ciResults={destination.resolve()}", *commands], check=True)
        counts = check_reports(destination / "reports", selected, model_nodes)
    except (subprocess.CalledProcessError, RuntimeError):
        # The synchronous sbt process has exited. Do not use this path for
        # KeyboardInterrupt/termination, when a native child may still be active.
        try:
            complete_failed_run(destination, retain_all=args.retain_failed_artifacts)
        except Exception as error:
            print(f"Failed-run artifact retirement failed: {error}", file=sys.stderr, flush=True)
        raise
    finally:
        stop.set()
        monitor.join()
        report(destination, "end (failed builds retained)")
    (destination / "counts.json").write_text(json.dumps(counts, indent=2) + "\n")


def main():
    inventory = json.loads(Path("ci/scala-suites.json").read_text())
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("group", nargs="?", choices=(*inventory, "unit", "all", "check-discovery"),
                        help="Named group; unit runs all non-model groups; all also runs model")
    parser.add_argument("--list", action="store_true", help="List groups and exact suites without running sbt")
    parser.add_argument("--model", default="ci_chain_int8")
    parser.add_argument("--source", choices=("integer", "onnx"), default="integer")
    parser.add_argument("--parallelism", type=int, choices=(1, 2, 4), default=1)
    parser.add_argument("--pipelining", choices=("0", "1"), default=os.environ.get("PIPELINING", "0"))
    parser.add_argument("--retain-failed-artifacts", action="store_true",
                        help="Keep all failed native build files; default releases PCH/object/archive bulk")
    args = parser.parse_args()
    if args.list:
        print(json.dumps(inventory, indent=2))
        return
    if args.group is None:
        parser.error("a group is required unless --list is used")
    if args.group == "check-discovery":
        check_discovery(Path("target/ci-suites.txt").read_text().splitlines(), inventory)
        return
    Path("build").mkdir(exist_ok=True)
    # Prevent overlapping CI invocations from retiring another invocation's files.
    # Direct sbt users must still honor the repository's exclusive-checkout rule.
    with Path("build/ci-simulation.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        run(args, inventory)


if __name__ == "__main__":
    main()
