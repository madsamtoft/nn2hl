#!/usr/bin/env python3
"""Summarize saved Vivado board builds as Markdown and CSV without running Vivado."""

import argparse
import csv
import hashlib
import json
import os
import re
import sys
from collections import Counter
from itertools import groupby
from pathlib import Path
from urllib.parse import quote

from cycle_summary_common import cycle_value, escape
from sim_summarize_cycles import MEASUREMENT, summary_rows

HERE = Path(__file__).resolve().parent
CONFIG = re.compile(r'p(\d+)(-dual)?(-pipeline)?')
RESOURCES = {'Slice LUTs': 'LUTs', 'Register as Flip Flop': 'FFs',
             'Block RAM Tile': 'BRAM', 'DSPs': 'DSPs'}
FIELDS = ('model parallelism dualport pipeline part top status reason stage '
          'LUTs LUTs_pct FFs FFs_pct BRAM BRAM_pct DSPs DSPs_pct wns tns whs MHz '
          'pipeline_version additional_read_latency additional_write_latency pipeline_structures read_schedule '
          'fpga_cycles latency_ms verification passed mismatches sim_cycles sim_vectors '
          'rtl_sha256 bitstream_sha256 board log utilization timing fpga_result sim_log').split()


def utilization(path):
    values = {}
    for line in path.read_text().splitlines():
        cells = [s.strip() for s in line.strip().strip('|').split('|')]
        name = RESOURCES.get(cells[0].rstrip('*'))
        if name and len(cells) >= 4:
            values[name] = cells[1]
            values[name + '_pct'] = cells[-1].rstrip('%')
    return values


def timing(path):
    lines = iter(path.read_text().splitlines())
    for line in lines:
        if 'WNS(ns)' in line and 'WHS(ns)' in line:
            for data in lines:
                if data.strip().strip('- '):
                    fields = data.split()
                    if len(fields) >= 5 and all(re.fullmatch(r'[+-]?\d+(?:\.\d+)?', fields[i])
                                                for i in (0, 1, 4)):
                        return dict(wns=fields[0], tns=fields[1], whs=fields[4])
                    break
            break
    return {}


def diagnostic(log):
    """Prefer the original Vivado error over downstream wait_on_runs messages."""
    errors = []
    with log.open(errors='replace') as source:
        for line in source:
            if line.startswith('Timing failed'):
                return 'Timing failed', line.strip()
            if line.startswith(('ERROR:', 'FATAL:')):
                errors.append(line.strip())
    if not errors:
        return '', ''
    limits = []
    for line in errors:
        if '[DRC UTLZ-' in line:
            label = line.split(' (This design')[0].removeprefix('ERROR: ')
            counts = re.search(r'requires (\d+) of such cell types but only (\d+)', line)
            if counts:
                label += f' ({counts[1]} required, {counts[2]} available)'
            limits.append(label)
    if limits:
        return 'DRC failed', ' / '.join(dict.fromkeys(limits))
    error = errors[0]
    stage = re.search(r'\[(Synth|Place|Route|DRC|Opt) ', error)
    return (stage[1] if stage else 'Build') + ' failed', error[:350]


def simulations(directory):
    results = {}
    for sweep in sorted(directory.glob('test_model_sweep_*')):
        summary = sweep / 'summary.log'
        if not summary.exists():
            summary = sweep / 'summary.tsv'
        if not summary.is_file():
            continue
        with summary.open() as source:
            for row in summary_rows(source):
                if row['log'] == '-':
                    continue
                log = sweep / row['log']
                if not log.is_file():
                    print(f'Missing simulation log: {log}', file=sys.stderr)
                    continue
                with log.open(errors='replace') as stream:
                    command = stream.readline()
                    model = re.search(r'\bQUANT_MODEL=(\S+)', command)
                    if not model:
                        continue
                    key = (model[1], int(row['parallelism']), {'0': 0, '1': 1, 'false': 0, 'true': 1}[row['dualport']],
                           int(row['pipelining']))
                    values = MEASUREMENT.findall(stream.read()) if row['status'] == 'PASSED' else []
                    results[key] = dict(sim_log=log, sim_cycles=cycle_value(values) if values else row['status'],
                                        sim_vectors=len(values))
    return results


def verification(directory):
    results = {}
    for path in sorted(directory.glob('fpga_test_sweep_*/*/*/*/result.json')):
        try:
            record = json.loads(path.read_text())
        except json.JSONDecodeError as exc:
            print(f'{path}: {exc}', file=sys.stderr)
            continue
        receipt = record.get('build_receipt')
        if not receipt or not receipt.get('bitstream_sha256'):
            continue
        key = (record['quantized_model'], record['parallelism'], record['dualport'],
               int(record['pipelining']), receipt['bitstream_sha256'])
        results[key] = path
    return results


def add_verification(row, path, receipt, reports):
    record = json.loads(path.read_text())
    row['fpga_result'] = path
    if record['build_receipt'] != receipt or record['bitstream_sha256'] != receipt['bitstream_sha256']:
        row['verification'] = 'Receipt mismatch'
        return
    hashes = {Path(k).name: v for k, v in record['routed_report_sha256'].items()}
    for name in ('route_utilization.rpt', 'route_timing.rpt'):
        report = reports / name
        if not report.exists() or hashlib.sha256(report.read_bytes()).hexdigest() != hashes.get(name):
            row['verification'] = 'Report mismatch'
            return
    row.update(verification=record['result'], passed=record['passed'],
               mismatches=len(record['numerical_mismatches']))
    if record['result'] == 'PASS':
        cycles = cycle_value([v['actual_model_execution_cycles'] for v in record['vectors']])
        row['fpga_cycles'] = cycles
        if cycles.isdigit() and row.get('MHz'):
            row['latency_ms'] = f"{int(cycles) / (1000 * float(row['MHz'])):.5f}"


def saved_pipeline(path, receipt):
    """Only attach the elaboration recorded at build time, including older versions."""
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != receipt.get('rtl_identity_sha256'):
        raise ValueError(f'RTL identity differs from build receipt: {path}')
    identity = json.loads(data)
    plan = identity.get('memory_pipeline')
    if not plan or 'lanes' not in plan or 'banks' not in plan:
        return None, {}
    if identity.get('top') != receipt.get('top'):
        raise ValueError(f'RTL top differs from build receipt: {path}')
    p = identity['parallelism']
    if (plan['lanes'] != p or plan['banks'] <= 0 or
            p not in (plan['banks'], 2 * plan['banks'])):
        raise ValueError(f'Invalid lane or bank geometry: {path}')
    key = identity['model'], p, plan['banks'] != p, int(plan['enabled'])
    fields = dict(pipeline_version=plan['version'],
                  additional_read_latency=plan['additional_read_latency'],
                  additional_write_latency=plan['additional_write_latency'])
    for source, field in (('structures', 'pipeline_structures'), ('read_schedule', 'read_schedule')):
        if source in plan:
            fields[field] = json.dumps(plan[source], separators=(',', ':'))
    return key, fields


def summarize(board, key, simulations, verified, identity=None):
    reports = board / 'reports'
    receipt_file = board / 'build-receipt.txt'
    receipt = {}
    if receipt_file.is_file():
        receipt = dict(line.split('=', 1) for line in receipt_file.read_text().splitlines() if '=' in line)
    fields = {}
    isolated = key is None
    if isolated:
        key, fields = saved_pipeline(identity, receipt)
        if key is None:
            raise ValueError(f'No pipeline identity for isolated run: {identity}')
    elif receipt.get('rtl_identity_sha256') and identity and identity.is_file():
        # A newer elaboration can replace the generated files of a saved build.
        try:
            recorded, metadata = saved_pipeline(identity, receipt)
            if recorded == key:
                fields = metadata
        except ValueError as exc:
            print(exc, file=sys.stderr)
    model, p, dual, pipeline = key
    row = dict(model=model, parallelism=p, dualport=int(dual), pipeline=pipeline,
               part=receipt['part'] if isolated else board.parent.parent.name,
               top=receipt['top'] if isolated else board.parent.name, board=board, **fields)
    row.update(simulations.get(key, {}))
    if receipt:
        row.update(MHz=receipt.get('clock_output_mhz'), rtl_sha256=receipt.get('rtl_identity_sha256'),
                   bitstream_sha256=receipt.get('bitstream_sha256'))
    logs = [f for f in (board / 'logs').glob('*.log') if f.name.startswith(('build-', 'synth-'))]
    status = reason = ''
    log = max(logs, key=lambda f: f.name.split('-', 1)[1], default=None)
    if log:
        row['log'] = log
        status, reason = diagnostic(log)
    # Earlier route reports may survive a failed rebuild or a later synth-only run.
    synth_only = log is not None and log.name.startswith('synth-')
    if status != 'Synth failed' and not (synth_only and status):
        stages = ('synth',) if synth_only or status not in ('', 'Timing failed') else ('route', 'synth')
        for stage in stages:
            report = reports / f'{stage}_utilization.rpt'
            if report.is_file():
                row.update(stage=stage, utilization=report, **utilization(report))
                break
        timing_path = reports / 'route_timing.rpt'
        if 'route' in stages and timing_path.is_file():
            row.update(timing=timing_path, **timing(timing_path))
    if not status and any(float(row.get(k, 0)) < 0 for k in ('wns', 'tns', 'whs')):
        status, reason = 'Timing failed', 'Negative routed slack'
    if receipt and any(receipt.get(k) != str(row[k]) for k in ('model', 'parallelism', 'part', 'top')):
        status, reason = 'Invalid receipt', 'Build identity differs from directory'
    if receipt and receipt.get('pipelining') != str(pipeline):
        status, reason = 'Invalid receipt', 'Pipeline differs from directory'
    if not status:
        if row.get('stage') == 'synth' and (synth_only or not log and not receipt):
            status = 'Synth only'
        elif receipt.get('implementation') == receipt.get('timing') == 'PASS':
            status = 'PASS'
            if row.get('stage') != 'route' or not all(k in row for k in (*RESOURCES.values(), 'wns', 'whs')):
                status, reason = 'Incomplete', 'Missing or unreadable routed measurements'
        else:
            status = 'Incomplete'
            reason = 'No passing build receipt or explicit error found'
    row.update(status=status, reason=reason)
    if status == 'PASS':
        path = verified.get((*key, row.get('bitstream_sha256')))
        if path:
            add_verification(row, path, receipt, reports)
    return row


def markdown(rows, output, root):
    def link(label, path):
        return f'[{escape(label)}]({quote(os.path.relpath(path, output.parent))})'

    counts = Counter(r['status'] for r in rows)
    origin = link(os.path.relpath(root, output.parent), root) if root else 'individual run directories'
    lines = ['# Vivado board builds', '', f'{len(rows)} builds from {origin}', '',
             '| Build status | Count |', '| --- | ---: |',
             *(f'| {status} | {count} |' for status, count in counts.most_common()), '',
             'Resource counts include device utilization in parentheses. Rows marked synth are estimates. '
             'Slack is routed only. A dash means unavailable. PASS requires a passing build receipt.', '',
             'Read and write cycles are additional latency from the recorded memory plan. '
             'Network counts list concurrent outputs at each registered level.', '',
             'FPGA cycles require matching receipts and routed report hashes. Latency uses the receipt clock. '
             + ('Simulation uses the latest sweep matching model and configuration.'
                if root else 'Individual runs exclude sweep data because its keys omit pipeline versions.'), '']
    for (p, dual, pipeline, part, top), group in groupby(rows, configuration):
        lines += [f"## P={p}, DUALPORT={dual}, PIPELINING={pipeline} · {part} · {top}", '',
                  '| Model | Build | Resources | Plan | Read +cycles | Write +cycles | LUTs | FFs | BRAM tiles | DSPs | WNS (ns) | TNS (ns) | WHS (ns) | MHz | FPGA cycles | ms | FPGA passed | Mismatches | Sim cycles | Sim vectors |',
                  '| --- | --- | --- |' + ' ---: |' * 17]
        notes = []
        for r in group:
            def cell(field, source=None):
                value = r.get(field)
                if value is None:
                    return '—'
                return link(value, r[source]) if source and source in r else escape(value)

            counts = [f"{r[k]} ({r[k + '_pct']}%)" if k in r else '—' for k in RESOURCES.values()]
            cells = [cell('model', 'board'), cell('status', 'log'), cell('stage', 'utilization'),
                     cell('pipeline_version'), cell('additional_read_latency'), cell('additional_write_latency'),
                     *counts, cell('wns', 'timing'), cell('tns'), cell('whs'), cell('MHz'),
                     cell('fpga_cycles', 'fpga_result'), cell('latency_ms'), cell('passed'),
                     cell('mismatches'), cell('sim_cycles', 'sim_log'), cell('sim_vectors')]
            lines.append('| ' + ' | '.join(cells) + ' |')
            if r.get('pipeline_structures'):
                structures = json.loads(r['pipeline_structures'])
                if structures:
                    levels = ', '.join(f"{escape(name)} ({escape(net['kind'])}) " +
                                       ' → '.join(map(str, net['levels'])) for name, net in structures.items())
                    notes.append(f"- **{cell('model', 'board')} v{cell('pipeline_version')}** {levels}")
            if r['reason']:
                notes.append(f"- **{cell('model', 'log')}** {escape(r['reason'])}")
            if r.get('verification', 'PASS') != 'PASS':
                notes.append(f"- **{cell('model', 'fpga_result')}** FPGA verification: {cell('verification')}")
        lines.append('')
        if notes:
            lines.extend([*notes, ''])
    output.write_text('\n'.join(lines), encoding='utf-8')


def configuration(row):
    return tuple(row[k] for k in ('parallelism', 'dualport', 'pipeline', 'part', 'top'))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('path', nargs='?', type=Path,
                        help='build root (default: vivado/build)')
    parser.add_argument('--rtl-root', type=Path, help='RTL tree for the build root (default: generated/fpga)')
    parser.add_argument('--runs', nargs='+', type=Path,
                        help='completed run directories containing rtl/identity.json and vivado/board')
    parser.add_argument('--logs', type=Path, help='optional sweep directory (default: logs beside build or repo logs for vivado/build)')
    parser.add_argument('--markdown', type=Path, default=HERE / 'vivado_summary.md',
                        help='Markdown destination (default: logs/vivado_summary.md)')
    args = parser.parse_args()
    rows = []
    if args.runs:
        if args.path or args.logs or args.rtl_root:
            parser.error('--runs takes board and RTL directories from each run')
        root = None
        for run in args.runs:
            # Sweep simulation keys cannot distinguish pipeline revisions.
            rows.append(summarize(run / 'vivado/board', None, {}, {}, run / 'rtl/identity.json'))
    else:
        root = (args.path or HERE.parent / 'vivado/build').resolve()
        if not root.is_dir():
            parser.error(f'build directory does not exist: {root}')
        rtl = args.rtl_root or HERE.parent / 'generated/fpga'
        logs = args.logs or (HERE if root == HERE.parent / 'vivado/build' else root.parent / 'logs')
        if args.logs and not logs.is_dir():
            parser.error(f'logs directory does not exist: {logs}')
        sims, verified = simulations(logs), verification(logs)
        for board in sorted(root.glob('*/p*/*/*/board')):
            model, config = board.relative_to(root).parts[:2]
            match = CONFIG.fullmatch(config)
            if match and board.is_dir():
                key = model, int(match[1]), bool(match[2]), int(bool(match[3]))
                rows.append(summarize(board, key, sims, verified, rtl / model / config / 'identity.json'))
    if not rows:
        parser.error(f'no board builds found under {root}')
    rows.sort(key=configuration)
    markdown(rows, args.markdown, root)
    writer = csv.DictWriter(sys.stdout, fieldnames=FIELDS, lineterminator='\n')
    writer.writeheader()
    writer.writerows(rows)


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, KeyError) as exc:
        sys.exit(f'Cannot summarize builds: {exc}')
