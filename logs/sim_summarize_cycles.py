#!/usr/bin/env python3
"""Summarize simulation sweep execution cycles as CSV and Markdown."""

import argparse
import re
import sys
from pathlib import Path

from cycle_summary_common import cycle_value, write_outputs

MEASUREMENT = re.compile(r"Round\s+\d+\s+vector\s+\d+:\s+execution=(\d+)\s+cycles")


def summary_rows(source):
    columns = source.readline().split()
    required = {'model', 'parallelism', 'dualport', 'pipelining', 'status', 'log'}
    if not required.issubset(columns):
        raise ValueError(f'{source.name}: missing required columns')
    for number, line in enumerate(source, start=2):
        fields = line.split()
        if not fields:
            continue
        if len(fields) != len(columns):
            raise ValueError(f'{source.name}:{number}: expected {len(columns)} fields, got {len(fields)}')
        yield dict(zip(columns, fields))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('path', nargs='?', type=Path, default=Path(__file__).resolve().parent,
                        help='summary file, test_model_sweep_* directory, or parent directory')
    parser.add_argument('--markdown', type=Path, help='Markdown output path (default: DIRECTORY/sim_cycles.md)')
    args = parser.parse_args()
    if args.path.is_file():
        summaries = [args.path]
        directory = args.path.parent
    elif args.path.is_dir():
        directory = args.path
        sweeps = ([directory] if directory.name.startswith('test_model_sweep_') else
                  sorted(p for p in directory.glob('test_model_sweep_*') if p.is_dir()))
        summaries = []
        for sweep in sweeps:
            summary = sweep / 'summary.log'
            if not summary.exists() and (sweep / 'summary.tsv').is_file():
                summary = sweep / 'summary.tsv'
            summaries.append(summary)
    else:
        parser.error(f'path does not exist: {args.path}')
    if not summaries:
        print(f'No test_model_sweep_* directories found under {directory}', file=sys.stderr)
        return 1
    result, errors = [], 0
    for summary in summaries:
        sweep = summary.parent
        try:
            with summary.open(encoding='utf-8') as source:
                for row in summary_rows(source):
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
                                       model=row['model'], parallelism=int(row['parallelism']), dualport=row['dualport'],
                                       pipeline=row['pipelining'], total_vectors=len(values), execution_cycles=cycles))
        except (OSError, UnicodeError, ValueError) as exc:
            print(f'{sweep}: {exc}', file=sys.stderr)
            errors += 1
    result.sort(key=lambda row: (row['sweep'], row['model'], row['parallelism'],
                                 row['pipeline'], row['dualport']))
    try:
        write_outputs(result, sys.stdout, args.markdown or directory / 'sim_cycles.md')
    except OSError as exc:
        print(f'Markdown export: {exc}', file=sys.stderr)
        return 1
    return 1 if errors else 0


if __name__ == '__main__':
    sys.exit(main())
