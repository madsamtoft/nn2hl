"""Run reviewed suite groups and reject missing discovery or empty/partial reports."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET


def check_discovery(discovered, inventory):
    expected = {suite for group in inventory.values() for suite in group}
    if len(expected) != sum(map(len, inventory.values())):
        raise RuntimeError("Suite inventory contains duplicates")
    if not discovered or set(discovered) != expected:
        raise RuntimeError(f"Scala suite inventory drift: missing={sorted(expected - set(discovered))}; "
                           f"unclassified={sorted(set(discovered) - expected)}")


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
    if model_nodes is not None and found["generator.ModelReferenceTest"] != model_nodes:
        raise RuntimeError("Node suite did not verify every expanded model node")
    if model_nodes is not None and found["top.ModelTopTest"] != 2:
        raise RuntimeError("Complete-model suite must run both ordinary reference and protocol stress tests")
    print(f"Verified {len(found)} suites and {sum(found.values())} tests: {found}", flush=True)
    return found


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("group", choices=("unit", "model"))
    parser.add_argument("--model", default="ci_chain_int8")
    parser.add_argument("--source", choices=("integer", "onnx"), default="integer")
    parser.add_argument("--parallelism", type=int, choices=(1, 2, 4), default=1)
    args = parser.parse_args()
    inventory = json.loads(Path("ci/scala-suites.json").read_text())
    selected = inventory[args.group]
    flags = ["-Dsimulator=verilator", f"-Dparallelism={args.parallelism}", "-Dtests=2", "-Dnn2hl.verify=true",
             "-DrequantizeFractionalBits=32", "-DsoftmaxFractionalBits=24",
             f"-Dmodel={args.model}", f"-DreferenceSource={args.source}"]
    subprocess.run(["sbt", *flags, "ciDiscover"], check=True)
    check_discovery(Path("target/ci-suites.txt").read_text().splitlines(), inventory)
    model_nodes = None
    if args.group == "model":
        # Verify existence and provenance before sbt can instantiate any suite.
        from ci.check_references import check_model
        model_nodes = check_model(args.model, args.source)
    else:
        for fixture in ("simple_mnist_int8", "tiny_conv_int8", "shared_conv_int8", "channel_address_int8"):
            path = Path("src/test/resources/models") / fixture / "model.json"
            if not path.is_file():
                raise RuntimeError(f"Missing deterministic fixture: {path}")
    reports = Path("target/test-reports")
    if reports.exists():
        shutil.rmtree(reports)
    # Shared pseudo-random helpers and simulator output paths require serial suites.
    subprocess.run(["sbt", *flags, "set Test / parallelExecution := false",
                    "testOnly " + " ".join(selected)], check=True)
    counts = check_reports(reports, selected, model_nodes)
    destination = Path("build/ci-results") / f"{args.group}-{args.model}-{args.source}-p{args.parallelism}"
    destination.mkdir(parents=True, exist_ok=True)
    shutil.copytree(reports, destination / "reports", dirs_exist_ok=True)
    (destination / "counts.json").write_text(json.dumps(counts, indent=2) + "\n")


if __name__ == "__main__":
    main()
