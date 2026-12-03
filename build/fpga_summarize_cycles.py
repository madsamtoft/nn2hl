#!/usr/bin/env python3
"""Summarize FPGA sweep execution cycles as CSV and Markdown."""

import argparse
import csv
import sys
from pathlib import Path

from cycle_summary_common import cycle_value, write_outputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', nargs='?', type=Path, default=Path(__file__).resolve().parent,
                        help='build directory or an fpga_test_sweep_* directory')
    parser.add_argument('--markdown', type=Path, help='Markdown output path (default: DIRECTORY/fpga_cycles.md)')
    args = parser.parse_args()
    if not args.directory.is_dir():
        parser.error(f'not a directory: {args.directory}')
    csv.field_size_limit(sys.maxsize)
    sweeps = ([args.directory] if args.directory.name.startswith('fpga_test_sweep_') else
              sorted(p for p in args.directory.glob('fpga_test_sweep_*') if p.is_dir()))
    if not sweeps:
        print(f'No fpga_test_sweep_* directories found under {args.directory}', file=sys.stderr)
        return 1
    result, errors = [], 0
    for sweep in sweeps:
        try:
            with (sweep / 'summary.tsv').open(newline='', encoding='utf-8') as source:
                rows = csv.DictReader(source, delimiter='\t')
                required = {'model', 'parallelism', 'dualport', 'pipelining', 'status'}
                if not rows.fieldnames or not required.issubset(rows.fieldnames):
                    raise ValueError('missing required summary.tsv columns')
                for row in rows:
                    name = f"{row['model']}_p{row['parallelism']}_dualport{row['dualport']}_pipeline{row['pipelining']}"
                    run = sweep / name
                    values, total = [], 0
                    status = row['status'].upper()
                    cycles = 'skipped' if status == 'SKIPPED' else 'error'
                    if status != 'SKIPPED':
                        try:
                            paths = sorted(run.rglob('vectors.csv'))
                            if len(paths) != 1:
                                raise ValueError(f'expected one vectors.csv, found {len(paths)}')
                            with paths[0].open(newline='', encoding='utf-8') as vectors:
                                reader = csv.DictReader(vectors)
                                if not reader.fieldnames or 'actual_model_execution_cycles' not in reader.fieldnames:
                                    raise ValueError('missing actual_model_execution_cycles column')
                                for vector in reader:
                                    total += 1
                                    raw = vector['actual_model_execution_cycles']
                                    if raw is not None and raw.strip():
                                        value = int(raw)
                                        if value < 0:
                                            raise ValueError(f'row {total + 1}: negative cycle count')
                                        values.append(value)
                            if status == 'PASSED' and len(values) == total:
                                cycles = cycle_value(values)
                        except (OSError, UnicodeError, csv.Error, ValueError) as exc:
                            print(f'{run}: {exc}', file=sys.stderr)
                        errors += cycles in ('error', 'mismatch')
                    result.append(dict(sweep=sweep.name, run=str(run) if status != 'SKIPPED' else str(sweep),
                                       model=row['model'], parallelism=row['parallelism'], dualport=row['dualport'],
                                       pipeline=row['pipelining'], total_vectors=total, execution_cycles=cycles))
        except (OSError, UnicodeError, csv.Error, ValueError) as exc:
            print(f'{sweep}: {exc}', file=sys.stderr)
            errors += 1
    try:
        write_outputs(result, sys.stdout, args.markdown or args.directory / 'fpga_cycles.md')
    except OSError as exc:
        print(f'Markdown export: {exc}', file=sys.stderr)
        return 1
    return 1 if errors else 0


if __name__ == '__main__':
    sys.exit(main())
