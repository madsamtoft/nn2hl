"""Sequential Mini physical verification, strict references and checkpointed reports.

Run as `python -m scripts.fpga_verify`; Make is the public interface.
"""
import argparse
import csv
from datetime import datetime, timezone
import io
import json
import math
import os
from pathlib import Path
import re
import signal
import subprocess
import time
import traceback
import uuid
from contextlib import contextmanager

from scripts import fpga_uart as host
from scripts.fpga_identity import pipeline_identity, model_identity, rtl_hashes, receipt_hashes
from scripts.input_quantization import input_configuration, MNIST_CONTRACT, MODELS
from verification.reference.provenance import ProvenanceError, read_json, sha256, validate_references

TOP = 'ShengtengMiniTop'
PROFILE = 'shengteng_mini'
PART = 'xc7a200tfbv484-2'
XDC = Path('vivado/constraints/artix7_200t_mini.xdc')
ASYNC_IO = Path('vivado/clocking/async_io.tcl')


PARALLELISMS = {1, 2, 4, 8, 16}
TIMING_CHECKS = ('no_clock', 'constant_clock', 'unconstrained_internal_endpoints', 'multiple_clock',
                 'generated_clocks', 'loops', 'partial_input_delay', 'partial_output_delay', 'latch_loops')


def build_metrics(board):
    """Read diagnostics only; absent or incomplete reports never imply timing failure."""
    metrics = {}
    timing = board / 'reports/route_timing.rpt'
    if timing.is_file():
        match = re.search(r'^\s*WNS\(ns\)\s+TNS\(ns\)[^\n]*\n[^\n]*\n([^\n]+)',
                          timing.read_text(), re.MULTILINE)
        if match:
            try:
                values = [float(value) for value in match[1].split()]
                if len(values) == 12 and all(math.isfinite(value) for value in values):
                    metrics.update(zip(('wns', 'tns', 'setup_failing_endpoints', 'setup_endpoints',
                                        'whs', 'ths', 'hold_failing_endpoints', 'hold_endpoints',
                                        'wpws', 'tpws', 'pulse_failing_endpoints', 'pulse_endpoints'), values))
            except ValueError:
                pass
    for stage in ('route', 'synth'):
        utilization = board / f'reports/{stage}_utilization.rpt'
        if not utilization.is_file():
            continue
        text = utilization.read_text()
        for key, label in (('lut', 'Slice LUTs'), ('ff', 'Slice Registers'),
                           ('dsp', 'DSPs'), ('bram', 'Block RAM Tile')):
            match = re.search(r'\|\s*' + label + r'\s*\|\s*([\d,.]+)\s*\|', text)
            if match and key not in metrics:
                metrics[key] = float(match[1].replace(',', ''))
                metrics[key + '_source'] = stage
    return metrics

class Failure(RuntimeError):
    def __init__(self, category, message):
        super().__init__(message)
        self.category = category


def resolve_model(name):
    if not re.fullmatch(r'[A-Za-z0-9_]+', name):
        raise Failure('missing_artifact', f'Invalid model name: {name!r}')
    return name if name.endswith('_int8') else ('gan_generator_int8' if name == 'gan' else name + '_int8')


def references_present(model):
    directory = Path('verification/vectors') / model
    # A marker, manifest, node directory or lone pair is evidence, never permission
    # to regenerate. Only an absent or completely empty directory can be prepared.
    return directory.exists() and (not directory.is_dir() or any(directory.iterdir()))


def artifact_snapshot(model):
    """Check extracted identities before generating references; never repair JSON."""
    metadata = Path('artifacts') / model / 'model.json'
    data = read_json(metadata)
    for key, expected in (('name', model), ('source', model + '.onnx')):
        if key in data and data[key] != expected:
            raise ProvenanceError(f'Model artifact identity: {metadata} {key} expected={expected!r} '
                                  f'observed={data.get(key)!r}')
    identity = model_identity(model)
    snapshot = {str(metadata): identity['model_sha256'],
                str(Path('artifacts') / (model + '.onnx')): sha256(Path('artifacts') / (model + '.onnx'))}
    snapshot.update({str(metadata.parent / name): digest for name, digest in identity['parameter_sha256'].items()})
    for path in snapshot:
        if Path(path).stat().st_size == 0:
            raise ProvenanceError(f'Empty model artifact: {path}')
    return snapshot


def select_port(override=None, ports=None):
    if override:
        return override
    ports = host.list_ports.comports() if ports is None else ports
    matches = [p.device for p in ports if (p.vid, p.pid) == (0x1A86, 0x7523)]
    if len(matches) != 1:
        raise Failure('serial_port_failure', f'Expected one CH340 1A86:7523; found {len(matches)}: '
                      f'{matches}. Set UART_PORT explicitly.')
    return matches[0]


def discover(model, precision, artifacts=Path('artifacts'), vectors=Path('verification/vectors')):
    """Validate the entire manifest cohort before selecting any UART vector.

    The current schema defines consecutive test_indices. Do not infer pairs from
    directory order, silently accept gaps, or validate only a convenient prefix.
    """
    directory = vectors / model
    guidance = (f'No valid reference vectors available in {directory}. Generate them explicitly with '
                f'`make reference-only MODEL={model} TEST_VECTORS=<count>` using existing artifacts; '
                'preserve any trusted or failing references before regeneration.')
    if not directory.exists() or not any(directory.iterdir()):
        raise Failure('missing_references', guidance)
    if not (directory / 'reference.json').is_file():
        raise ProvenanceError(f'Missing reference manifest: {directory / "reference.json"}. {guidance}')
    manifest = read_json(directory / 'reference.json')
    if not isinstance(manifest, dict):
        raise ProvenanceError('Reference manifest must be an object')
    if type(manifest.get('tests')) is int and manifest['tests'] == 0:
        raise ProvenanceError(f'Invalid manifest: tests must be positive. {guidance}')
    result = validate_references(model, 'integer', manifest.get('tests'), precision,
                                 directory, artifacts, allow_legacy=False)
    metadata = artifacts / model / 'model.json'
    data = read_json(metadata)
    for kind in ('inputs', 'outputs'):
        if len(data[kind]) != 1:
            raise Failure('unsupported', 'Physical execution requires a single tensor chain')
        shape = data[kind][0]['shape']
        if not shape or shape[0] != 1 or any(type(d) is not int or d <= 0 for d in shape):
            raise Failure('unsupported', f'Expected batch size 1 and positive {kind} shape')
    for info, tensor in ((data['inputs'][0], data['inputs'][0]['name']),
                         (data['outputs'][0], data['outputs'][0]['tensor'])):
        if data['quantization'][tensor].get('type') != 'int8':
            raise Failure('unsupported', 'Physical UART requires signed INT8 input and output quantization')
    input_count, output_count = host.load_tensor_sizes(metadata)
    pairs = []
    for index in manifest['test_indices']:
        inp, out = (directory / f'{kind}_{index:03d}.hex' for kind in ('input', 'output'))
        tensors = []
        for path in (inp, out):
            tokens = path.read_text().split()
            if not tokens or any(not re.fullmatch(r'(?:0[xX])?[0-9a-fA-F]{1,2}', token) for token in tokens):
                raise ProvenanceError(f'Malformed INT8 reference: vector={index} file={path}')
            tensors.append(bytes(int(token, 16) for token in tokens))
        tx, expected = tensors
        if len(tx) != input_count or len(expected) != output_count:
            raise Failure('invalid_reference_provenance', f'Vector {index} length disagrees with model I/O')
        pairs.append({'index': index, 'input': str(inp), 'expected_reference': str(out),
                      'input_sha256': manifest['vector_sha256'][inp.name],
                      'expected_sha256': manifest['vector_sha256'][out.name],
                      'tx': tx, 'expected_bytes': expected})
    identity = model_identity(model, artifacts)
    snapshot = {str(directory / name): digest for name, digest in manifest['vector_sha256'].items()}
    snapshot.update({str(metadata): identity['model_sha256'],
                     str(artifacts / (model + '.onnx')): manifest['onnx_sha256']})
    snapshot.update({str(artifacts / model / name): digest for name, digest in identity['parameter_sha256'].items()})
    snapshot[str(directory / 'reference.json')] = sha256(directory / 'reference.json')
    return {'manifest': str(directory / 'reference.json'), 'manifest_sha256': snapshot[str(directory / 'reference.json')],
            'provenance': result, 'identity': identity, 'snapshot': snapshot,
            'input_elements': input_count, 'output_elements': output_count, 'pairs': pairs}


def discover_samples(model, precision, directory, mode):
    """Validate paired manual MNIST samples without rewriting trusted references."""
    from scripts.input_quantization import MNIST_CONTRACT
    directory = directory.resolve()
    report_path = directory / 'report.json'
    report = read_json(report_path)
    config = input_configuration(model, 'raw-uint8', MNIST_CONTRACT)
    if (report['model'] != model or report['precision'] != precision or
            report.get('input_contract') != MNIST_CONTRACT or report['uart_expected_source'] != 'integer' or
            report['input_quantization'] != config['input_quantization']):
        raise ProvenanceError('Manual sample model, preprocessing or precision differs')
    snapshot = {str(report_path): sha256(report_path)}
    for name, digest in report['artifact_sha256'].items():
        path = Path(name)
        if sha256(path) != digest:
            raise ProvenanceError(f'Manual sample artifact changed: {path}')
        snapshot[str(path)] = digest
    identity = model_identity(model)
    required = {str((Path('artifacts') / model / 'model.json').resolve()): identity['model_sha256']}
    required.update({str((Path('artifacts') / model / name).resolve()): digest
                     for name, digest in identity['parameter_sha256'].items()})
    required[str((Path('artifacts') / f'{model}.onnx').resolve())] = config['artifact_sha256'][f'{model}.onnx']
    supplied = {str(Path(name).resolve()): digest for name, digest in report['artifact_sha256'].items()}
    if any(supplied.get(name) != digest for name, digest in required.items()):
        raise ProvenanceError('Manual sample report is missing selected model artifact identities')
    generated = report['generated_sha256']
    for name, digest in generated.items():
        if Path(name).name != name or sha256(directory / name) != digest:
            raise ProvenanceError(f'Manual sample file changed or invalid: {name}')
        snapshot[str(directory / name)] = digest
    pairs = []
    input_count, output_count = host.load_tensor_sizes(Path('artifacts') / model / 'model.json')
    for sample in report['samples']:
        digit = sample['label']
        if type(digit) is not int or digit not in range(10):
            raise ProvenanceError('Invalid MNIST label')
        raw, quantized, out = (directory / f'{digit}{suffix}' for suffix in
                              ('.raw-u8.bin', '.quantized-i8.bin', '.expected.hex'))
        if any(p.name not in generated for p in (raw, quantized, out)):
            raise ProvenanceError('Manual sample pair is missing from hashes')
        raw_bytes, quantized_bytes = raw.read_bytes(), quantized.read_bytes()
        if bytes(config['lut'][v] for v in raw_bytes) != quantized_bytes:
            raise ProvenanceError('Manual raw pixels do not reproduce quantized input')
        inp = raw if mode == 'raw-uint8' else quantized
        tx, expected = inp.read_bytes(), host.load_tensor(out, 'hex')
        if len(tx) != input_count or len(expected) != output_count:
            raise ProvenanceError('Manual sample tensor length differs from model')
        pairs.append(dict(index=digit, input=str(inp), expected_reference=str(out), tx=tx,
                          expected_bytes=expected, input_sha256=sha256(inp), expected_sha256=sha256(out)))
    if not pairs or len({p['index'] for p in pairs}) != len(pairs):
        raise ProvenanceError('Manual sample report must contain unique nonempty samples')
    return dict(manual=True, manifest=str(report_path), manifest_sha256=sha256(report_path),
                provenance=report, identity=identity, snapshot=snapshot, pairs=pairs,
                input_elements=input_count, output_elements=output_count,
                sample_files=sorted(p.name for p in directory.iterdir()))


def unchanged_references(refs):
    """Guard the validated snapshot without rediscovering or selecting a new cohort."""
    directory = Path(refs['manifest']).parent
    if refs.get('manual'):
        if sorted(p.name for p in directory.iterdir()) != refs['sample_files']:
            raise ProvenanceError('Manual sample file set changed during verification')
        for path, digest in refs['snapshot'].items():
            if sha256(path) != digest:
                raise ProvenanceError(f'Manual sample or model changed: {path}')
        return
    if (directory / '.reference-in-progress').exists():
        raise ProvenanceError(f'Reference generation started during campaign: {directory}')
    expected_paths = {Path(p) for p in refs['snapshot'] if Path(p).is_relative_to(directory) and p.endswith('.hex')}
    if set(directory.rglob('*.hex')) != expected_paths:
        raise ProvenanceError(f'Reference file set changed during campaign: {directory}')
    expected_dirs = {p.parent for p in expected_paths if p.parent != directory}
    actual_dirs = {p for p in (directory / 'nodes').iterdir() if p.is_dir()} if (directory / 'nodes').exists() else set()
    if actual_dirs != expected_dirs:
        raise ProvenanceError(f'Reference node directories changed during campaign: {directory}')
    for path, digest in refs['snapshot'].items():
        if sha256(path) != digest:
            raise ProvenanceError(f'Reference or model changed during campaign: {path}')


def atomic_text(path, text):
    tmp = path.with_suffix(path.suffix + '.tmp')
    tmp.write_text(text)
    tmp.replace(path)


def counts(config):
    rows = config['vectors']
    return {key: sum(v['status'] == status for v in rows)
            for key, status in [('passed', 'PASS'), ('failed', 'FAIL'), ('skipped', 'SKIP')]}


def save_report(directory, report):
    """Each file is atomically replaced; summary.json is the canonical checkpoint."""
    sweep = report['mode'] == 'sweep'
    lines = ['# FPGA physical verification', '', f"Run status: **{report['status']}**", '']
    if report.get('preparations'):
        lines += ['| Model | Training/export | Extraction | References | Vectors | Manifest SHA256 | Error |',
                  '| --- | --- | --- | --- | ---: | --- | --- |']
        for prep in report['preparations']:
            reason = prep.get('error', '').replace('|', '\\|').replace('\n', ' ')
            lines.append(f"| {prep['model']} | {prep['training']} | {prep['extraction']} | {prep['references']} | "
                         f"{prep['vector_count']} | {prep.get('reference_manifest_sha256', '')} | {reason} |")
            dest = directory / prep['directory']
            dest.mkdir(parents=True, exist_ok=True)
            atomic_text(dest / 'result.json', json.dumps(prep, indent=2) + '\n')
        lines += ['']
    lines += (['| Model | P | Pipelining | Vectors | Passed | Failed | Skipped | Result |',
               '| --- | ---: | --- | ---: | ---: | ---: | ---: | --- |'] if sweep else
              ['| Model | P | Vectors | Passed | Failed | Skipped | Result |',
               '| --- | ---: | ---: | ---: | ---: | ---: | --- |'])
    output = io.StringIO()
    fields = ['model', 'quantized_model', 'parallelism', 'discovered', 'passed', 'failed', 'skipped',
              'result', 'build_status', 'timing_status', 'programming_status', 'bitstream_sha256',
              'fpga_top', 'board_profile', 'elapsed_seconds', 'category', 'error',
              'training', 'extraction', 'references', 'reference_manifest', 'reference_manifest_sha256']
    if sweep:
        fields += ['pipelining', 'required_pipelining', 'selected_implementation', 'verification_id']
    elif report['mode'] == 'program':
        fields += ['dualport', 'pipelining', 'source_verification_id', 'source_rtl_dir', 'source_build_root']
    writer = csv.DictWriter(output, fields)
    writer.writeheader()
    for config in report['configurations']:
        config.update(counts(config))
        config['uart_protocol_errors'] = [v for v in config['vectors'] if v.get('category') in
            ('uart_timeout', 'incomplete_response', 'unexpected_extra_data', 'uart_protocol_error', 'serial_port_failure')]
        config['numerical_mismatches'] = [v['index'] for v in config['vectors'] if v.get('category') == 'numerical_mismatch']
        reason = config.get('category') or ('numerical_mismatch' if config['numerical_mismatches'] else
                                             'uart_failure' if config['uart_protocol_errors'] else '')
        label = config['result'] + (f' ({reason})' if reason else '')
        pipeline_cell = f"{int(config['pipelining'])} | " if sweep else ''
        lines.append(f"| {config['model']} | {config['parallelism']} | {pipeline_cell}{config['discovered']} | "
                     f"{config['passed']} | {config['failed']} | {config['skipped']} | {label} |")
        writer.writerow({key: config.get(key) for key in fields})
        dest = directory / config['directory']
        dest.mkdir(parents=True, exist_ok=True)
        atomic_text(dest / 'result.json', json.dumps(config, indent=2) + '\n')
        for attempt in config.get('build_attempts', []):
            attempt_dest = directory / attempt['directory']
            attempt_dest.mkdir(parents=True, exist_ok=True)
            atomic_text(attempt_dest / 'result.json', json.dumps(attempt, indent=2) + '\n')
    lines += ['', 'Latency fields describe host observations and nominal 8N1 wire time. '
              'Actual model execution cycles are hardware measurements, independent of numerical PASS/FAIL.', '']
    for config in report['configurations']:
        lines += [f"- [{config['model']} P={config['parallelism']} details]({config['directory']}/result.json): "
                  f"{config.get('error', config['result'])}"]
        for attempt in config.get('build_attempts', []):
            lines.append(f"  - [PIPELINING={int(attempt['pipelining'])}]({attempt['directory']}/result.json): "
                         f"{attempt['build_status']}; {attempt.get('error', 'selected')}; "
                         f"metrics: {attempt.get('metrics', {})}; build ID: {attempt['verification_id']}")
    if report.get('error'):
        lines += ['', report['error']]
    atomic_text(directory / 'summary.md', '\n'.join(lines) + '\n')
    atomic_text(directory / 'results.csv', output.getvalue())
    vector_output = io.StringIO()
    vector_fields = ['model', 'parallelism', 'index', 'status', 'category', 'input_sha256', 'expected_sha256',
                     'expected_output', 'received_output', 'mismatch_count', 'first_mismatch', 'mismatches',
                     'actual_model_execution_cycles', 'host_end_to_end_seconds', 'host_tx_drain_seconds',
                     'nominal_uart_transfer_seconds', 'trace', 'error']
    vector_writer = csv.DictWriter(vector_output, vector_fields)
    vector_writer.writeheader()
    for config in report['configurations']:
        for row in config['vectors']:
            vector_writer.writerow({k: (config[k] if k in ('model', 'parallelism') else
                                        json.dumps(row[k]) if isinstance(row.get(k), (list, dict)) else row.get(k))
                                    for k in vector_fields})
    atomic_text(directory / 'vectors.csv', vector_output.getvalue())
    atomic_text(directory / 'summary.json', json.dumps(report, indent=2) + '\n')


@contextmanager
def hardware_lock(root):
    lock = root / 'build/fpga-verification.lock'
    lock.parent.mkdir(parents=True, exist_ok=True)
    try:
        lock.mkdir()
    except FileExistsError:
        raise Failure('serial_port_failure', f'Physical verification lock exists: {lock}. '
                      'If an earlier process was killed, confirm it has stopped before removing this directory.')
    try:
        (lock / 'owner.json').write_text(json.dumps({'pid': os.getpid(), 'utc': datetime.now(timezone.utc).isoformat()}))
        yield
    finally:
        (lock / 'owner.json').unlink(missing_ok=True)
        lock.rmdir()


def run_command(command, log, timeout, cwd):
    env = os.environ.copy()
    # No inherited jobserver, dry-run, keep-going or parallel Make flags.
    for key in ('MAKEFLAGS', 'MFLAGS', 'GNUMAKEFLAGS', 'MAKELEVEL', 'MAKEOVERRIDES'):
        env.pop(key, None)
    with log.open('w') as stream:
        stream.write(json.dumps(command) + '\n')
        stream.flush()
        process = subprocess.Popen(command, stdout=stream, stderr=subprocess.STDOUT,
                                   cwd=cwd, env=env, start_new_session=(os.name != 'nt'))
        try:
            return process.wait(timeout=timeout)
        except BaseException:
            if os.name != 'nt':
                os.killpg(process.pid, signal.SIGTERM)
            else:
                process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                if os.name != 'nt':
                    os.killpg(process.pid, signal.SIGKILL)
                else:
                    process.kill()
                process.wait()
            raise


class Campaign:
    def __init__(self, args, directory):
        self.args, self.directory = args, directory.resolve()
        self.root = Path.cwd()
        self.precision = {'requantize_fractional_bits': args.requantize, 'softmax_fractional_bits': args.softmax}
        self.report = {'schema_version': 1, 'started_utc': datetime.now(timezone.utc).isoformat(),
                       'status': 'RUNNING', 'mode': args.mode, 'preparations': [], 'configurations': []}
        self.config = None
        self.attempt = None
        self.reference_cache = {}
        self.reference_inventories = {}
        self.preparations = {}

    def checkpoint(self):
        save_report(self.directory, self.report)

    def stage(self, target, category, **overrides):
        c = self.attempt or self.config
        settings = dict(MODEL=c['model'], QUANT_MODEL=c['quantized_model'], PARALLELISM=c['parallelism'],
                        PIPELINING=int(c['pipelining']),
                        FPGA_PROFILE=PROFILE, FPGA_TOP=TOP, FPGA_PART=PART, FPGA_CLOCKING=1,
                        CLOCK_INPUT_MHZ=50, CLOCK_OUTPUT_MHZ=100, CLOCK_PRIMITIVE='PLL',
                        FPGA_BAUD_RATE=self.args.baud, FPGA_FAIL_TIMING=1,
                        FPGA_INPUT_MODE=self.args.input_mode, FPGA_INPUT_CONTRACT=self.args.input_contract or '',
                        FPGA_RTL_DIR=str((self.directory / c['directory'] / 'rtl').relative_to(self.root)),
                        FPGA_BUILD_ROOT=str((self.directory / c['directory'] / 'vivado').relative_to(self.root)),
                        FPGA_MESSAGE_DIR=str((self.directory / c['directory'] / 'messages').relative_to(self.root)),
                        FPGA_XDC_DIR=str(XDC.parent), FPGA_ASYNC_IO_TCL=str(ASYNC_IO),
                        FPGA_PROJECT='nn_' + c['quantized_model'], FPGA_VERIFICATION_ID=c['verification_id'],
                        REFERENCE_SOURCE='integer', LEGACY_REFERENCES='false',
                        REQUANTIZE_FRACTIONAL_BITS=self.args.requantize, SOFTMAX_FRACTIONAL_BITS=self.args.softmax,
                        FPGA_OPENFPGALOADER_ARGS='-c digilent')
        settings.update(overrides)
        if self.args.mode == 'program':
            settings.update(FPGA_RTL_DIR=str(self.args.rtl_dir),
                            FPGA_BUILD_ROOT=str(self.args.build_root),
                            DUALPORT=self.args.dualport)
        self.make_stage(c, target, category, settings)

    def make_stage(self, record, target, category, settings):
        number = len(record['stages']) + 1
        log = self.directory / record['directory'] / f'{number:02d}-{target}.log'
        command = ['make', '--no-print-directory', '-j1', target] + [f'{k}={v}' for k, v in settings.items()]
        entry = {'stage': target, 'log': str(log), 'status': 'RUNNING'}
        record['stages'].append(entry)
        self.checkpoint()
        print(f"[{record['directory']}] {target} (log: {log})", flush=True)
        started = time.monotonic()
        try:
            entry['exit_code'] = run_command(command, log, self.args.stage_timeout, self.root)
            entry['status'] = 'PASS' if entry['exit_code'] == 0 else 'FAIL'
        except (OSError, subprocess.TimeoutExpired) as error:
            entry.update(status='FAIL', error=str(error))
        except KeyboardInterrupt:
            entry.update(status='INTERRUPTED', error='Interrupted')
            raise
        finally:
            entry['elapsed_seconds'] = time.monotonic() - started
            self.checkpoint()
        if entry['status'] != 'PASS':
            raise Failure(category, f'{target} failed; see {log}')

    def prepare_model(self, model, quantized):
        """Prepare once, then freeze the same strictly validated cohort for every P."""
        if quantized in self.preparations:
            return
        prep = dict(model=model, quantized_model=quantized, directory=f'{model}/preparation',
                    training='NOT_RUN', extraction='NOT_RUN', references='NOT_RUN', vector_count=0,
                    status='RUNNING', stages=[], requested_seed=self.args.prepare_seed,
                    requested_vectors=self.args.prepare_vectors)
        self.preparations[quantized] = prep
        self.report['preparations'].append(prep)
        self.checkpoint()
        settings = dict(MODEL=model.removesuffix('_int8'), QUANT_MODEL=quantized,
                        REFERENCE_SOURCE='integer', LEGACY_REFERENCES='false',
                        REQUANTIZE_FRACTIONAL_BITS=self.args.requantize,
                        SOFTMAX_FRACTIONAL_BITS=self.args.softmax)
        current = 'training'
        try:
            onnx = Path('artifacts') / (quantized + '.onnx')
            metadata = Path('artifacts') / quantized / 'model.json'
            existing_references = references_present(quantized)
            manifest = Path('verification/vectors') / quantized / 'reference.json'
            if manifest.is_file():
                prep.update(reference_manifest=str(manifest), reference_manifest_sha256=sha256(manifest))
            if not onnx.exists():
                if existing_references:
                    raise Failure('missing_model_artifacts', f'Missing {onnx}; refusing to train over existing '
                                  'references. Restore the matching ONNX artifact.')
                self.make_stage(prep, 'train', 'training_export_failure', settings)
                if not onnx.is_file() or onnx.stat().st_size == 0:
                    raise Failure('training_export_failure', f'Training/export did not produce {onnx}')
                prep['training'] = 'generated'
            else:
                if not onnx.is_file() or onnx.stat().st_size == 0:
                    raise Failure('invalid_model_provenance', f'Invalid/empty ONNX artifact: {onnx}')
                prep['training'] = 'reused'
            current = 'extraction'
            missing = prep['training'] == 'generated' or not metadata.exists()
            if not missing:
                try:
                    artifact_snapshot(quantized)
                except FileNotFoundError:
                    missing = True
            if missing:
                if existing_references:
                    raise Failure('missing_model_artifacts', 'Missing extracted model/parameters with existing '
                                  'references; restore matching artifacts before verification.')
                self.make_stage(prep, 'extract', 'extraction_failure', dict(settings, ONNX_FILES=str(onnx)))
                prep['extraction'] = 'generated'
            else:
                prep['extraction'] = 'reused'
            snapshot = artifact_snapshot(quantized)
            prep['artifact_sha256'] = snapshot
            current = 'references'
            if not existing_references:
                # Recheck immediately before invoking the destructive generator.
                if references_present(quantized):
                    raise Failure('invalid_reference_provenance', 'References appeared during preparation; refusing replacement')
                self.make_stage(prep, 'reference-only', 'reference_generation_failure',
                                dict(settings, TEST_VECTORS=self.args.prepare_vectors,
                                     REFERENCE_SEED=self.args.prepare_seed))
                prep['references'] = 'generated'
            else:
                prep['references'] = 'reused'
            for path, digest in snapshot.items():
                if sha256(path) != digest:
                    raise ProvenanceError(f'Model artifact changed during preparation: {path}')
            refs = self.discover_references(quantized)
            self.reference_cache[quantized] = refs
            prep.update(status='PASS', vector_count=len(refs['pairs']), reference_manifest=refs['manifest'],
                        reference_manifest_sha256=refs['manifest_sha256'], quantized_model_identity=refs['identity'],
                        reference_seed=read_json(refs['manifest']).get('seed'))
        except Exception as error:
            if not isinstance(error, Failure):
                error_log = self.directory / prep['directory'] / 'preparation-error.log'
                error_log.write_text(traceback.format_exc())
                prep['error_log'] = str(error_log)
                failed_stage = prep['stages'][-1] if prep['stages'] else None
                if failed_stage and failed_stage['status'] == 'RUNNING':
                    failed_stage.update(status='FAIL', error=str(error))
                    category = {'train': 'training_export_failure', 'extract': 'extraction_failure',
                                'reference-only': 'reference_generation_failure'}[failed_stage['stage']]
                else:
                    category = ('invalid_reference_provenance' if current == 'references' else
                                'extraction_failure' if prep['extraction'] == 'generated' else 'invalid_model_provenance')
                error = Failure(category, f'{type(error).__name__}: {error}')
            prep.update(status='FAIL', category=error.category, error=str(error))
            prep[current] = 'failed'
            self.reference_cache[quantized] = error
        except KeyboardInterrupt:
            prep.update(status='INTERRUPTED', error='Interrupted')
            prep[current] = 'failed'
            raise
        finally:
            directory = Path('verification/vectors') / quantized
            prep['vector_count'] = len({int(match[1]) for path in directory.glob('*.hex')
                                       if (match := re.fullmatch(r'(?:input|output)_(\d+)\.hex', path.name))})
            self.checkpoint()

    def references(self, model):
        directory = Path('verification/vectors') / model
        if model not in self.reference_inventories:
            # Inventory actual identifiers for failure reports as well. Aliases,
            # unpaired files and undeclared files still fail strict discovery.
            indices = sorted({int(match[1]) for path in directory.glob('*.hex')
                              if (match := re.fullmatch(r'(?:input|output)_(\d+)\.hex', path.name))})
            self.reference_inventories[model] = indices
        if model not in self.reference_cache:
            try:
                self.reference_cache[model] = self.discover_references(model)
            except Failure as error:
                self.reference_cache[model] = error
        self.config['discovered'] = len(self.reference_inventories[model])
        self.config['vectors'] = [{'index': i, 'status': 'PENDING', 'uart_response_status': 'not_sent'}
                                  for i in self.reference_inventories[model]]
        refs = self.reference_cache[model]
        if isinstance(refs, Failure):
            raise refs
        return refs

    def discover_references(self, model):
        try:
            return discover(model, self.precision)
        except (OSError, ProvenanceError, ValueError, KeyError, TypeError) as error:
            message = (f'{error}\nNo vectors verified. Generate references explicitly with '
                       f'`make reference-only MODEL={model} TEST_VECTORS=<count>` using existing artifacts; '
                       'preserve trusted or failing references before regeneration.')
            raise Failure('invalid_reference_provenance', message) from error

    def validate_rtl(self, refs):
        c = self.attempt or self.config
        base = self.directory / c['directory']
        rtl = self.args.rtl_dir if self.args.mode == 'program' else base / 'rtl'
        identity = read_json(rtl / 'identity.json')
        expected = dict(refs['identity'], model=c['quantized_model'], parallelism=c['parallelism'],
                        top=TOP, profile=PROFILE, clock_input_mhz=50, clock_output_mhz=100,
                        primitive='PLL', baud=self.args.baud, precision=self.precision, rtl_sha256=rtl_hashes(rtl))
        expected.update(pipeline_identity(rtl, c['pipelining']))
        expected['input_configuration'] = input_configuration(c['quantized_model'], self.args.input_mode, self.args.input_contract)
        if identity != expected:
            raise Failure('build_identity_failure', 'Emitted RTL identity differs from selected model/configuration')
        if self.args.mode == 'program':
            elaboration = read_json(rtl / 'elaboration.json')
            if (elaboration.get('identity') != identity or
                    elaboration.get('dual_port_activation') is not (self.args.dualport == 'true')):
                raise Failure('build_identity_failure', 'Saved RTL dual-port selection differs from requested configuration')
        return identity

    def validate_build(self, refs):
        c = self.attempt or self.config
        base = self.directory / c['directory']
        rtl, board = base / 'rtl', base / 'vivado/board'
        if self.args.mode == 'program':
            rtl, board = self.args.rtl_dir, self.args.build_root / 'board'
            receipt_hashes(board, check=True)
        identity = self.validate_rtl(refs)
        receipt = dict(line.split('=', 1) for line in (board / 'build-receipt.txt').read_text().splitlines())
        required = {'top': TOP, 'part': PART, 'profile': PROFILE, 'model': c['quantized_model'],
                    'sources_top': TOP, 'synthesized_hierarchy': 'PASS',
                    'parallelism': str(c['parallelism']), 'pipelining': str(int(c['pipelining'])),
                    'clock_input_mhz': '50', 'clock_output_mhz': '100', 'primitive': 'PLL',
                    'timing': 'PASS', 'implementation': 'PASS',
                    'rtl_identity_sha256': sha256(rtl / 'identity.json'),
                    'project': (board / 'project' / ('nn_' + c['quantized_model'] + '.xpr')).relative_to(self.root).as_posix(),
                    'xdc': XDC.as_posix(), 'async_io_tcl': ASYNC_IO.as_posix()}
        if self.args.mode != 'program':
            required['verification_id'] = c['verification_id']
        if any(receipt.get(k) != v for k, v in required.items()):
            raise Failure('build_identity_failure', f'Vivado receipt does not match requested configuration: {receipt}')
        # Inspect actual routed reports, including pulse width and constraint
        # coverage. Deliberately asynchronous board ports retain their exceptions.
        timing = (board / 'reports/route_timing.rpt').read_text()
        checks = (board / 'reports/route_check_timing.rpt').read_text()
        if 'All user specified timing constraints are met.' not in timing:
            raise Failure('fpga_timing_failure', 'Routed setup/hold/pulse-width acceptance failed')
        for check in TIMING_CHECKS:
            if not re.search(r'checking ' + check + r' \(0\)', checks):
                raise Failure('fpga_timing_failure', f'Routed constraint coverage failed: {check}')
        methodology = (board / 'reports/route_methodology.rpt').read_text()
        if not re.search(r'Design State\s*:\s*Fully Routed', methodology):
            raise Failure('fpga_build_or_timing_failure', 'Implementation is not fully routed')
        report_base = self.root if self.args.mode == 'program' else base
        c['routed_report_sha256'] = {str(p.relative_to(report_base)): sha256(p) for p in (board / 'reports').glob('*.rpt')}
        bitstream = board / ('nn_' + c['quantized_model'] + '.bit')
        if not bitstream.is_file() or bitstream.stat().st_size == 0:
            raise Failure('missing_vector_or_artifact', f'Missing/empty bitstream: {bitstream}')
        if receipt.get('bitstream_sha256') != sha256(bitstream):
            raise Failure('build_identity_failure', 'Bitstream hash differs from Vivado build receipt')
        if not (board / 'project' / ('nn_' + c['quantized_model'] + '.xpr')).is_file():
            raise Failure('build_identity_failure', 'Missing persistent Vivado project for the accepted build')
        c.update(bitstream=str(bitstream), bitstream_sha256=sha256(bitstream), build_identity=identity,
                 build_receipt=receipt, timing_status='PASS', build_status='PASS',
                 xdc_sha256=sha256(XDC), async_io_sha256=sha256(ASYNC_IO))
        if self.args.mode == 'program':
            c.update(build_status='REUSED', source_verification_id=receipt.get('verification_id'),
                     source_rtl_dir=str(rtl), source_build_root=str(self.args.build_root))
        self.checkpoint()

    def routed_timing_failure(self, refs, error):
        """Require the existing Tcl timing-gate exit and complete routed evidence."""
        a = self.attempt
        if error.category != 'fpga_build_or_timing_failure' or not a['stages']:
            return False
        stage = a['stages'][-1]
        if stage.get('exit_code') != 2 or stage.get('error'):
            # GNU Make returns 2 for a failed recipe, including Vivado's timing gate.
            return False
        try:
            if 'Vivado build failed: Timing failed. See reports/route_timing.rpt.' not in Path(stage['log']).read_text():
                return False
            board = self.directory / a['directory'] / 'vivado/board'
            checks = (board / 'reports/route_check_timing.rpt').read_text()
            methodology = (board / 'reports/route_methodology.rpt').read_text()
            timing = (board / 'reports/route_timing.rpt').read_text()
            metrics = a['metrics']
            if (not re.search(r'Design State\s*:\s*Fully Routed', methodology) or
                    any(not re.search(r'checking ' + check + r' \(0\)', checks) for check in TIMING_CHECKS) or
                    'All user specified timing constraints are met.' in timing or
                    not (metrics.get('wns', 0) < 0 or metrics.get('whs', 0) < 0)):
                return False
            a['build_identity'] = self.validate_rtl(refs)
        except (OSError, ValueError, ProvenanceError, Failure):
            return False
        return True

    def sweep_build(self, refs):
        c = self.config
        c['build_attempts'] = []
        for pipelining in (False, True):
            a = self.attempt = dict(model=c['model'], quantized_model=c['quantized_model'],
                parallelism=c['parallelism'], pipelining=pipelining,
                directory=c['directory'] + f'/pipeline{int(pipelining)}',
                verification_id=uuid.uuid4().hex, stages=[], build_status='RUNNING',
                timing_status='NOT_RUN', bitstream_sha256=None)
            c['build_attempts'].append(a)
            (self.directory / a['directory']).mkdir(parents=True, exist_ok=False)
            c.update(build_status='RUNNING', pipelining=pipelining, verification_id=a['verification_id'])
            started = time.monotonic()
            try:
                try:
                    unchanged_references(refs)
                except (OSError, ProvenanceError) as error:
                    raise Failure('invalid_reference_provenance', str(error)) from error
                self.stage('fpga-build', 'fpga_build_or_timing_failure', FPGA_REUSE_BUILD=0)
                self.validate_build(refs)
            except BaseException as error:
                a.update(build_status='FAIL', timing_status='NOT_ACCEPTED',
                         category=getattr(error, 'category', 'artifact_or_infrastructure_failure'), error=str(error))
                a['metrics'] = build_metrics(self.directory / a['directory'] / 'vivado/board')
                timing_failure = isinstance(error, Failure) and self.routed_timing_failure(refs, error)
                if timing_failure:
                    a.update(category='fpga_timing_failure', timing_status='FAIL',
                             error=f"Routed setup/hold timing failed; see {a['stages'][-1]['log']}")
                self.checkpoint()
                if not pipelining and self.args.timing_fallback and timing_failure:
                    continue
                if timing_failure:
                    raise Failure('fpga_timing_failure', a['error']) from error
                raise
            finally:
                a['elapsed_seconds'] = time.monotonic() - started
                a['metrics'] = build_metrics(self.directory / a['directory'] / 'vivado/board')
                reports = self.directory / a['directory'] / 'vivado/board/reports'
                a['routed_report_sha256'] = {p.name: sha256(p) for p in reports.glob('*.rpt')}
                identity = self.directory / a['directory'] / 'rtl/identity.json'
                if identity.is_file():
                    a['rtl_identity_sha256'] = sha256(identity)
                bitstream = reports.parent / ('nn_' + c['quantized_model'] + '.bit')
                if bitstream.is_file():
                    a['bitstream_sha256'] = sha256(bitstream)
                self.checkpoint()
            c.update({key: value for key, value in a.items() if key not in
                      ('directory', 'stages', 'model', 'quantized_model', 'parallelism')})
            c['selected_implementation'] = a['directory']
            c['required_pipelining'] = pipelining
            self.checkpoint()
            return

    def program(self, recovery=False):
        c = self.config
        try:
            unchanged_references(self.reference_cache[c['quantized_model']])
        except (OSError, ProvenanceError) as error:
            raise Failure('invalid_reference_provenance', str(error)) from error
        # Recheck before every load, including recovery: never load a different image.
        if sha256(c['bitstream']) != c['bitstream_sha256']:
            raise Failure('build_identity_failure', 'Bitstream changed after validation')
        record = {'utc': datetime.now(timezone.utc).isoformat(), 'sram_only': True, 'status': 'RUNNING',
                  'recovery': recovery, 'bitstream_sha256': c['bitstream_sha256']}
        c['programming_records'].append(record)
        self.checkpoint()
        try:
            target = 'fpga-program-only' if self.args.mode == 'program' else 'fpga-program'
            self.stage(target, 'fpga_programming_failure', FPGA_REUSE_BUILD=1)
        except BaseException as error:
            record.update(status='INTERRUPTED' if isinstance(error, KeyboardInterrupt) else 'FAIL', error=str(error))
            self.checkpoint()
            raise
        record['status'] = 'PASS'
        c['programming_status'] = 'PASS'
        # Allow PLL lock/startup after SRAM loading. No reset or buffer flush.
        time.sleep(0.25)
        self.checkpoint()

    def uart_vectors(self, refs):
        c = self.config
        uart = None
        synchronized = True
        recovery_count = 0
        try:
            for row, pair in zip(c['vectors'], refs['pairs']):
                if not synchronized:
                    row.update(status='SKIP', category='lost_synchronization', error='Recovery unavailable or failed')
                    self.checkpoint()
                    continue
                print(f"[{c['model']} P={c['parallelism']}] vector {row['index']}", flush=True)
                # Recheck hashes against the cached cohort; never select new vectors.
                try:
                    unchanged_references(refs)
                except (OSError, ValueError, KeyError, TypeError, ProvenanceError, Failure) as error:
                    row.update(status='FAIL', category='invalid_reference_provenance', error=str(error))
                    self.checkpoint()
                    continue
                trace_path = self.directory / c['directory'] / f"vector-{row['index']:03d}"
                trace = host.TransactionTrace(trace_path)
                row['trace'] = str(trace_path)
                started = time.monotonic()
                try:
                    if uart is None:
                        c['uart_port'] = select_port(self.args.port)
                        uart = host.serial.Serial(port=c['uart_port'], baudrate=self.args.baud,
                            bytesize=host.serial.EIGHTBITS, parity=host.serial.PARITY_NONE,
                            stopbits=host.serial.STOPBITS_ONE, timeout=0.05, write_timeout=self.args.timeout,
                            xonxoff=False, rtscts=False, dsrdtr=False, exclusive=True)
                    output, cycles = host.transact(uart, pair['tx'], refs['output_elements'], self.args.timeout,
                                                  self.args.guard, trace, input_elements=refs['input_elements'])
                    row['actual_model_execution_cycles'] = cycles
                    print(f"[{c['model']} P={c['parallelism']}] vector {row['index']}: cycles={cycles}", flush=True)
                    row['received_output'] = signed(output)
                    mismatches = [{'index': i, 'expected': host.byte_to_int8(e), 'actual': host.byte_to_int8(a)}
                                  for i, (e, a) in enumerate(zip(pair['expected_bytes'], output)) if e != a]
                    row.update(status='FAIL' if mismatches else 'PASS', category='numerical_mismatch' if mismatches else None,
                               uart_response_status='complete', mismatches=mismatches, mismatch_count=len(mismatches),
                               first_mismatch=mismatches[0] if mismatches else None)
                except (TimeoutError, host.ProtocolError, OSError, Failure) as error:
                    response = b''.join(bytes.fromhex(e['hex']) for e in trace.events
                                        if e['event'] == 'rx' and e['phase'] == 'model_output')
                    cycle_bytes = b''.join(bytes.fromhex(e['hex']) for e in trace.events
                                          if e['event'] == 'rx' and e['phase'] == 'cycle_count')
                    category = ('incomplete_response' if response else 'uart_timeout') if isinstance(error, TimeoutError) else (
                        'unexpected_extra_data' if isinstance(error, host.ProtocolError) and 'trailing' in str(error) else
                        'uart_protocol_error' if isinstance(error, host.ProtocolError) else 'serial_port_failure')
                    row.update(status='FAIL', category=category, uart_response_status=category,
                               received_output=signed(response), received_cycle_count_hex=cycle_bytes.hex(' '), error=str(error))
                    synchronized = False
                finally:
                    row['host_end_to_end_seconds'] = time.monotonic() - started
                    starts = [e['elapsed_ns'] for e in trace.events if e['event'] == 'transaction_start']
                    drains = [e['elapsed_ns'] for e in trace.events if e['event'] == 'host_tx_drained']
                    row['host_tx_drain_seconds'] = (drains[-1] - starts[0]) / 1e9 if starts and drains else None
                    row['nominal_uart_transfer_seconds'] = (len(trace.tx) + len(trace.rx)) * 10 / self.args.baud
                    row.setdefault('actual_model_execution_cycles', None)
                    trace.finish(row['status'], category=row.get('category'), error=row.get('error'))
                    self.checkpoint()
                if not synchronized and uart is not None:
                    uart.close()
                    uart = None
                if not synchronized and row is not c['vectors'][-1] and self.args.mode != 'uart' and recovery_count < self.args.recoveries:
                    recovery_count += 1
                    recovery = {'after_vector': row['index'], 'attempt': recovery_count, 'status': 'RUNNING'}
                    c['recoveries'].append(recovery)
                    self.checkpoint()
                    try:
                        self.program(recovery=True)
                        recovery['status'] = 'PASS'
                        synchronized = True
                    except Failure as error:
                        recovery.update(status='FAIL', category=error.category, error=str(error))
                        c['programming_status'] = 'FAIL'
                    self.checkpoint()
        finally:
            if uart is not None:
                uart.close()

    def configuration(self, model, parallelism):
        started = time.monotonic()
        self.attempt = None
        c = self.config = {'model': model, 'quantized_model': self.args.quant_model or resolve_model(model),
            'parallelism': parallelism, 'pipelining': False if self.args.mode == 'sweep' else os.environ.get('PIPELINING', '0') == '1', 'directory': f'{model}/p{parallelism}', 'verification_id': uuid.uuid4().hex,
            'fpga_top': TOP, 'board_profile': PROFILE, 'vectors': [], 'discovered': 0, 'stages': [],
            'programming_records': [], 'recoveries': [], 'build_status': 'NOT_RUN', 'timing_status': 'NOT_RUN',
            'programming_status': 'EXTERNAL_UNKNOWN' if self.args.mode == 'uart' else 'NOT_RUN',
            'bitstream_sha256': None, 'result': 'RUNNING', 'elapsed_seconds': 0}
        if self.args.mode == 'program':
            c['dualport'] = self.args.dualport == 'true'
        self.report['configurations'].append(c)
        prep = self.preparations.get(c['quantized_model'])
        if prep:
            c.update({key: prep[key] for key in ('training', 'extraction', 'references',
                                               'reference_manifest', 'reference_manifest_sha256') if key in prep})
            c['preparation'] = prep['directory'] + '/result.json'
        self.checkpoint()
        try:
            if self.args.mode != 'program' and parallelism not in PARALLELISMS:
                raise Failure('unsupported', f'Physical campaign supports PARALLELISM={", ".join(map(str, sorted(PARALLELISMS)))}')
            if self.args.input_mode == 'raw-uint8' and not self.args.samples:
                raise Failure('unsupported', 'Raw input requires --samples with paired original MNIST pixels')
            input_configuration(c['quantized_model'], self.args.input_mode, self.args.input_contract)
            refs = (discover_samples(c['quantized_model'], self.precision, self.args.samples, self.args.input_mode)
                    if self.args.samples else self.references(c['quantized_model']))
            self.reference_cache[c['quantized_model']] = refs
            if self.args.mode == 'uart':
                host.validate_input_identity(Path('artifacts') / c['quantized_model'] / 'model.json',
                                             self.args.input_mode, self.args.identity)
            c['input_mode'] = self.args.input_mode
            if self.args.identity:
                c['selected_identity'] = str(self.args.identity)
                c['selected_identity_sha256'] = sha256(self.args.identity)
            c.update(discovered=len(refs['pairs']), reference_manifest=refs['manifest'],
                     reference_manifest_sha256=refs['manifest_sha256'], quantized_model_identity=refs['identity'],
                     input_elements=refs['input_elements'], output_elements=refs['output_elements'])
            c['vectors'] = [dict({k: v for k, v in pair.items() if k not in ('tx', 'expected_bytes')},
                                status='PENDING', expected_output=signed(pair['expected_bytes']), received_output=[],
                                uart_response_status='not_sent') for pair in refs['pairs']]
            self.checkpoint()
            try:
                unchanged_references(refs)
            except (OSError, ProvenanceError) as error:
                raise Failure('invalid_reference_provenance', str(error)) from error
            if self.args.mode != 'uart':
                # fpga-build already depends on compile-model: exactly one elaboration/build.
                if self.args.mode == 'program':
                    c['build_status'] = 'RUNNING'
                    try:
                        self.validate_build(refs)
                    except (OSError, ValueError, ProvenanceError) as error:
                        raise Failure('build_identity_failure', f'Existing build validation failed: {error}') from error
                elif self.args.mode == 'sweep':
                    self.sweep_build(refs)
                else:
                    c['build_status'] = 'RUNNING'
                    self.stage('fpga-build', 'fpga_build_or_timing_failure')
                    self.validate_build(refs)
                c['programming_status'] = 'RUNNING'
                self.program()
            self.uart_vectors(refs)
            c.update(counts(c))
            c['result'] = 'PASS' if c['passed'] == c['discovered'] and c['discovered'] > 0 else 'FAIL'
        except Failure as error:
            c.update(result='UNSUPPORTED' if error.category == 'unsupported' else 'FAIL',
                     category=error.category, error=str(error))
            if c['build_status'] == 'RUNNING':
                c.update(build_status='FAIL', timing_status='NOT_ACCEPTED')
            if c['programming_status'] == 'RUNNING':
                c['programming_status'] = 'FAIL'
        except Exception as error:
            error_log = self.directory / c['directory'] / 'infrastructure-error.log'
            error_log.write_text(traceback.format_exc())
            c.update(result='FAIL', category='artifact_or_infrastructure_failure',
                     error=f'{type(error).__name__}: {error}', error_log=str(error_log))
        finally:
            if c['build_status'] == 'RUNNING':
                c.update(build_status='FAIL', timing_status='NOT_ACCEPTED')
            if c['programming_status'] == 'RUNNING':
                c['programming_status'] = 'FAIL'
            for row in c['vectors']:
                if row['status'] == 'PENDING':
                    row.update(status='FAIL' if c.get('category') in ('invalid_reference_provenance', 'missing_model_artifacts') else 'SKIP',
                               category=c.get('category', 'interrupted'), error=c.get('error', 'Interrupted'))
            c['elapsed_seconds'] = time.monotonic() - started
            self.checkpoint()
        print(f"[{model} P={parallelism}] {c['result']}: {counts(c)} {c.get('error', '')}", flush=True)

    def run(self):
        self.checkpoint()
        try:
            with hardware_lock(self.root):
                for model in self.args.models:
                    if self.args.mode in ('verify', 'sweep') and not self.args.samples and any(p in PARALLELISMS for p in self.args.parallelisms):
                        self.prepare_model(model, self.args.quant_model or resolve_model(model))
                    for parallelism in self.args.parallelisms:
                        self.configuration(model, parallelism)
            self.report['status'] = 'PASS' if all(c['result'] == 'PASS' for c in self.report['configurations']) else 'FAIL'
        except (KeyboardInterrupt, Failure) as error:
            self.report.update(status='INTERRUPTED' if isinstance(error, KeyboardInterrupt) else 'FAIL', error=str(error))
            if self.config and self.config['result'] == 'RUNNING':
                self.config.update(result='FAIL', category='interrupted', error='Interrupted')
        finally:
            self.report['finished_utc'] = datetime.now(timezone.utc).isoformat()
            self.checkpoint()
        columns = ('Model', 'P', 'Vectors', 'Passed', 'Failed', 'Skipped', 'Result')
        rows = [(str(c['model']), str(c['parallelism']), str(c['discovered']),
                str(c['passed']), str(c['failed']), str(c['skipped']), str(c['result']))
                for c in self.report['configurations']]
        if self.args.mode == 'sweep':
            columns = columns[:2] + ('Pipelining',) + columns[2:]
            rows = [row[:2] + (str(int(c['pipelining'])),) + row[2:]
                    for row, c in zip(rows, self.report['configurations'])]
        widths = [max(len(columns[i]), max((len(row[i]) for row in rows), default=0)) for i in range(len(columns))]
        def format_row(row):
            return ' | '.join(f'{value:<{width}}' for value, width in zip(row, widths))
        print()
        print(format_row(columns))
        print('-+-'.join('-' * width for width in widths))
        for row in rows:
            print(format_row(row))
        print(f"{self.report['status']}; report: {self.directory / 'summary.md'}", flush=True)
        return 0 if self.report['status'] == 'PASS' else 1


def signed(data):
    return [host.byte_to_int8(value) for value in data]


def arguments(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=('uart', 'verify', 'sweep', 'program'),
                        help='program: validate/program an existing build and test existing references only')
    parser.add_argument('--build-root', type=Path, help='Existing FPGA_BUILD_ROOT (program mode only)')
    parser.add_argument('--rtl-dir', type=Path, help='Existing FPGA_RTL_DIR (program mode only)')
    parser.add_argument('--dualport', choices=('false', 'true'), default='false')
    parser.add_argument('--models', nargs='+', required=True)
    parser.add_argument('--quant-model')
    parser.add_argument('--input-mode', choices=('quantized', 'raw-uint8'), default='quantized')
    parser.add_argument('--input-contract')
    parser.add_argument('--identity', type=Path)
    parser.add_argument('--samples', type=Path, help='Paired MNIST directory from generate_digits')
    parser.add_argument('--parallelisms', nargs='+', type=int, default=[1])
    parser.add_argument('--port')
    parser.add_argument('--baud', type=int, default=host.DEFAULT_BAUD)
    parser.add_argument('--timeout', type=float, default=30)
    parser.add_argument('--guard', type=float, default=.15)
    parser.add_argument('--stage-timeout', type=float, default=7200)
    parser.add_argument('--report-dir', type=Path)
    parser.add_argument('--recoveries', type=int, default=1)
    parser.add_argument('--no-timing-fallback', dest='timing_fallback', action='store_false',
                        help='Disable sweep retry with PIPELINING=1 after routed setup/hold failure')
    parser.add_argument('--requantize', type=int, default=32)
    parser.add_argument('--softmax', type=int, default=24)
    parser.add_argument('--prepare-vectors', type=int, default=10,
                        help='Generation count only when references are absent (never a verification limit)')
    parser.add_argument('--prepare-seed', type=int, default=0)
    args = parser.parse_args(argv)
    if args.prepare_vectors <= 0:
        parser.error('--prepare-vectors must be positive')
    if any(not math.isfinite(v) or v <= 0 for v in (args.timeout, args.guard, args.stage_timeout)) or args.baud <= 0 or args.recoveries < 0:
        parser.error('Timeouts and baud must be positive; recoveries must be nonnegative')
    if args.mode != 'sweep' and (len(args.models) != 1 or len(args.parallelisms) != 1):
        parser.error('uart/verify/program require exactly one model and parallelism')
    if args.mode == 'program':
        if not args.build_root or not args.rtl_dir:
            parser.error('program requires --build-root and --rtl-dir; no build or data preparation is performed')
        for path in (args.build_root, args.rtl_dir):
            if not path.resolve().is_relative_to(Path.cwd()):
                parser.error('Existing build and RTL paths must be inside the repository')
        args.build_root = args.build_root.resolve()
        args.rtl_dir = args.rtl_dir.resolve()
        p = args.parallelisms[0]
        if p <= 0 or p & (p - 1) or (args.dualport == 'true' and p == 1):
            parser.error('program requires power-of-two parallelism; dual-port requires P>=2')
    elif args.build_root or args.rtl_dir:
        parser.error('--build-root/--rtl-dir are only for program mode')
    if args.mode == 'sweep' and args.quant_model:
        parser.error('Sweep resolves each model independently; --quant-model is only for uart/verify/program')
    for name in args.models + ([args.quant_model] if args.quant_model else []):
        try:
            resolve_model(name)
        except Failure as error:
            parser.error(str(error))
    if args.input_mode == 'raw-uint8':
        selected = [args.quant_model or resolve_model(name) for name in args.models]
        if args.input_contract != MNIST_CONTRACT or any(name not in MODELS for name in selected):
            parser.error('Raw UInt8 requires supported MNIST classifiers and --input-contract mnist-totensor-f32-v1')
        if not args.samples:
            parser.error('Raw UInt8 verification requires --samples with original/quantized MNIST pairs')
        if args.mode == 'uart' and not args.identity:
            parser.error('Raw UInt8 UART verification requires --identity for the programmed build')
    elif args.input_contract:
        parser.error('Quantized input does not use --input-contract')
    if len(set(args.models)) != len(args.models) or len(set(args.parallelisms)) != len(args.parallelisms):
        parser.error('Duplicate model/parallelism entries would reuse report paths')
    return args


def main(argv=None):
    args = arguments(argv)
    directory = (args.report_dir or Path('build/fpga-verification') /
                 (datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%S.%fZ') + '-' + uuid.uuid4().hex[:8])).resolve()
    if not directory.is_relative_to(Path.cwd()):
        raise SystemExit('--report-dir must be inside the repository (also mounted into Vivado Docker)')
    directory.mkdir(parents=True, exist_ok=False)
    def interrupted(signum, frame):
        raise KeyboardInterrupt(f'Signal {signum}')
    signal.signal(signal.SIGTERM, interrupted)
    return Campaign(args, directory).run()


if __name__ == '__main__':
    raise SystemExit(main())
