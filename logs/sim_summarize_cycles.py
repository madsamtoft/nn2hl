#!/usr/bin/env python3
"""Summarize simulation sweep execution cycles as CSV and Markdown."""

import argparse
import csv
import re
import sys
from pathlib import Path

from cycle_summary_common import cycle_value, write_outputs

MEASUREMENT = re.compile(r"Round\s+\d+\s+vector\s+\d+:\s+execution=(\d+)\s+cycles")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', nargs='?', type=Path, default=Path(__file__).resolve().parent,
                        help='build directory or a test_model_sweep_* directory')
    parser.add_argument('--markdown', type=Path, help='Markdown output path (default: DIRECTORY/sim_cycles.md)')
    args = parser.parse_args()
    if not args.directory.is_dir():
        parser.error(f'not a directory: {args.directory}')
    sweeps = ([args.directory] if args.directory.name.startswith('test_model_sweep_') else
              sorted(p for p in args.directory.glob('test_model_sweep_*') if p.is_dir()))
    if not sweeps:
        print(f'No test_model_sweep_* directories found under {args.directory}', file=sys.stderr)
        return 1
    result, errors = [], 0
    for sweep in sweeps:
        try:
            with (sweep / 'summary.tsv').open(newline='', encoding='utf-8') as source:
                rows = csv.DictReader(source, delimiter='\t')
                required = {'model', 'parallelism', 'dualport', 'pipelining', 'status', 'log'}
                if not rows.fieldnames or not required.issubset(rows.fieldnames):
                    raise ValueError('missing required summary.tsv columns')
                for row in rows:
                    values = []
                    status = row['status'].upper()
                    cycles = 'skipped' if status == 'SKIPPED' else 'error'
                    if status != 'SKIPPED':
                        log = sweep / row['log']
                        try:
                            values = [int(value) for value in MEASUREMENT.findall(log.read_text(encoding='utf-8'))]
                            if status == 'PASSED':
                                cycles = cycle_value(values)
                        except (OSError, UnicodeError) as exc:
                            print(f'{log}: {exc}', file=sys.stderr)
                        errors += cycles in ('error', 'mismatch')
                    result.append(dict(sweep=sweep.name, run=str(sweep / row['log']) if row['log'] != '-' else str(sweep),
                                       model=row['model'], parallelism=row['parallelism'], dualport=row['dualport'],
                                       pipeline=row['pipelining'], total_vectors=len(values), execution_cycles=cycles))
        except (OSError, UnicodeError, csv.Error, ValueError) as exc:
            print(f'{sweep}: {exc}', file=sys.stderr)
            errors += 1
    try:
        write_outputs(result, sys.stdout, args.markdown or args.directory / 'sim_cycles.md')
    except OSError as exc:
        print(f'Markdown export: {exc}', file=sys.stderr)
        return 1
    return 1 if errors else 0


if __name__ == '__main__':
    sys.exit(main())
