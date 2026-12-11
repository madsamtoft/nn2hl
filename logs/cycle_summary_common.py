"""Shared output formatting for simulation and FPGA cycle summaries."""

import csv
from itertools import groupby

FIELDS = ['run', 'model', 'parallelism', 'dualport', 'pipeline', 'total_vectors', 'execution_cycles']


def cycle_value(values):
    if not values:
        return 'error'
    return str(values[0]) if len(set(values)) == 1 else 'mismatch'


def write_outputs(rows, output, markdown):
    writer = csv.DictWriter(output, fieldnames=FIELDS, extrasaction='ignore', lineterminator='\n')
    writer.writeheader()
    writer.writerows(rows)
    lines = ['# Execution cycles', '']
    for sweep, sweep_rows in groupby(rows, key=lambda row: row['sweep']):
        lines.extend([f'## {escape(sweep)}', ''])
        for model, model_rows in groupby(sorted(sweep_rows, key=lambda row: row['model']), key=lambda row: row['model']):
            lines.extend([f'### {escape(model)}', '',
                          '| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |',
                          '| ---: | --- | ---: | ---: | ---: |'])
            for row in model_rows:
                lines.append('| ' + ' | '.join(escape(row[key]) for key in
                    ('parallelism', 'dualport', 'pipeline', 'total_vectors', 'execution_cycles')) + ' |')
            lines.append('')
    markdown.write_text('\n'.join(lines), encoding='utf-8')


def escape(value):
    return str(value).replace('\\', '\\\\').replace('|', '\\|').replace('\n', ' ')
