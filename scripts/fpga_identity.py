"""Bind emitted Mini RTL to the model, parameters and elaboration settings."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re

from verification.reference.provenance import read_json, sha256
from scripts.input_quantization import input_configuration


def _network(node, kinds, inputs=None):
    """Check internal geometry without reimplementing selection thresholds."""
    if not isinstance(node, dict):
        raise ValueError('Missing structural network')
    kind, n, radix, levels, depth = (node.get(k) for k in ('kind', 'inputs', 'radix', 'levels', 'depth'))
    if (type(n) is not int or type(radix) is not int or type(depth) is not int or
            not isinstance(levels, list) or depth != len(levels) or
            any(type(x) is not int or x <= 0 for x in levels)):
        raise ValueError('Invalid network dimensions')
    if not depth:
        if (kind, n, radix) != ('bypass', 0, 0):
            raise ValueError('Invalid bypass')
        return 0
    if (kind not in kinds or n <= 0 or (inputs is not None and n != inputs) or
            radix < (1 if kind == 'parallel' else 2)):
        raise ValueError('Invalid network type or group size')
    if kind == 'parallel':
        expected = [(n + radix - 1) // radix]
    else:
        expected = []
        size = n
        while True:
            size = (size + radix - 1) // radix
            expected.append(size)
            if size == 1:
                break
        if kind == 'distribution':
            expected = expected[:-1][::-1] + [n]
    if levels != expected:
        raise ValueError('Invalid registered network levels')
    return depth


def _groups(entry, count):
    return _network(entry.get('groups'), ('parallel',), count)


def pipeline_identity(directory, enabled):
    """Use the elaborator's selection, never a second Python selection rule."""
    path = directory / 'memory-pipeline.json'
    if not path.exists() and not enabled:
        return {}  # Existing disabled artifacts remain readable.
    plan = read_json(path)
    if plan.get('enabled') is not enabled or plan.get('version') != 32:
        raise ValueError('Memory pipeline selection differs from requested configuration')
    architecture = plan.get('architecture')
    if not isinstance(architecture, dict):
        raise ValueError('Missing architectural pipeline identity')
    lanes, banks = plan.get('lanes'), plan.get('banks')
    write = _network(architecture.get('write'), ('parallel',), lanes)
    control_depth = _network(architecture.get('control'), ('distribution',))
    latency = architecture.get('fabric_write_latency')
    group = architecture.get('control_group_size')
    if (type(latency) is not int or latency != write or
            type(group) is not int or group not in (0, 8) or
            type(architecture.get('registered_write_admission')) is not bool or
            any(type(architecture.get(k)) is not int
                for k in ('fabric_write_capacity', 'local_control_latency')) or
            architecture != dict(write=architecture["write"], control=architecture["control"],
                fabric_write_latency=latency, fabric_write_capacity=2 * latency,
                registered_write_admission=bool(latency), control_group_size=group,
                local_control_latency=control_depth) or bool(group) != bool(control_depth) or
            (not enabled and (latency or group)) or (group and not latency)):
        raise ValueError('Invalid architectural pipeline identity')
    boundaries = plan.get('boundaries')
    supported = ['read-initialization', 'read-classification', 'bank-eligibility', 'write-eligibility', 'write-command', 'ram-response', 'response-delivery']
    if (not isinstance(boundaries, list) or
            any(b not in supported for b in boundaries) or
            boundaries != [b for b in supported if b in boundaries]):
        raise ValueError('Invalid memory pipeline boundaries')
    networks = plan.get('structures')
    if not isinstance(networks, dict) or set(networks) != set(boundaries):
        raise ValueError('Memory structures do not match selected boundaries')
    local_mask = 'bank-eligibility' in boundaries
    slots = plan.get('slots')
    if local_mask and any(type(n) is not int or n <= 0 for n in (lanes, banks, slots)):
        raise ValueError('Invalid candidate mask ownership geometry')
    shapes = {
        'read-initialization': (('parallel',), lanes),
        'read-classification': (('parallel', 'selection'), None),
        'bank-eligibility': (('selection',), banks),
        'write-eligibility': (('selection',), banks),
        'write-command': (('reduction', 'parallel'), lanes),
        'ram-response': (('distribution',), plan.get('ram_response_data_groups')),
        'response-delivery': (('reduction',), lanes),
    }
    depths = {k: _network(v, *shapes[k]) for k, v in networks.items()}
    if not all(depths.values()):
        raise ValueError('Selected boundary has no registered structure')
    write_latency = sum(d for k, d in depths.items() if k.startswith('write-'))
    schedule = plan.get('read_schedule')
    if not isinstance(schedule, dict):
        raise ValueError('Missing read pipeline schedule')
    leaders = schedule.get('representative_distribution')
    leader_depth = _network(leaders, ('distribution',))
    if bool(leader_depth) != ('read-classification' in depths and depths.get('bank-eligibility', 0) > 1):
        raise ValueError('Invalid duplicate-address distribution')
    if leader_depth and leaders['inputs'] != (banks + leaders['radix'] - 1) // leaders['radix']:
        raise ValueError('Invalid duplicate-address group count')
    tags = depths.get('read-classification', 0)
    selection = depths.get('bank-eligibility', 0)
    overlap = max(0, min(tags, selection) - 1)
    preparation = max(depths.get('read-initialization', 0), tags - overlap, leader_depth)
    issue = schedule.get('completion_from_issue')
    returns = 1 + depths.get('ram-response', 0)
    delivery = depths.get('response-delivery', 0)
    alignment = max(0, returns - (delivery - 1)) if delivery > 1 else 0
    if (type(schedule.get('preparation_depth')) is not int or schedule['preparation_depth'] != preparation or
            type(schedule.get('tag_overlap')) is not int or schedule['tag_overlap'] != overlap or
            type(schedule.get('completion_alignment')) is not int or schedule['completion_alignment'] != alignment or
            issue is not (delivery > 1)):
        raise ValueError('Invalid read pipeline schedule')
    read_latency = preparation + selection + returns - 1 + delivery - min(returns, max(0, delivery - 1))
    admission = plan.get('registered_read_admission')
    if (type(admission) is not bool or
            admission != ('bank-eligibility' in boundaries and 'response-delivery' in boundaries)):
        raise ValueError('Invalid memory read admission identity')
    refill = plan.get('write_candidate_refill_interval')
    if type(refill) is not int or refill != max(1, write_latency):
        raise ValueError('Invalid write candidate refill identity')
    completion = plan.get('registered_write_completion')
    classification = plan.get('read_classification_format')
    groups = plan.get('ram_response_data_groups')
    width = plan.get('data_width')
    connections = plan.get('estimated_response_connections')
    initialization_terms = plan.get('estimated_read_initialization_terms')
    mask_control = plan.get('candidate_mask_control')
    logic_addresses = plan.get('conv_result_addresses_in_logic')
    if (type(logic_addresses) is not bool or
            (logic_addresses and (not enabled or type(lanes) is not int or lanes <= 1))):
        raise ValueError('Invalid Conv result-address resource identity')
    local_groups = lanes * slots if local_mask else 0
    expected_control = dict(
        ownership='local-valid' if local_mask else ('slot-prepared' if 'bank-eligibility' in boundaries else 'none'),
        local_groups=local_groups, exclusion_lanes_per_group=banks if local_mask else 0,
        reused_valid_bits=local_groups, additional_register_bits=0, additional_latency=0)
    if (not isinstance(mask_control, dict) or mask_control != expected_control or
            any(type(mask_control.get(k)) is not int for k in expected_control if k != 'ownership')):
        raise ValueError('Invalid candidate mask ownership identity')
    classifier = networks.get('read-classification')
    if classifier:
        count = banks if classifier['kind'] == 'selection' else lanes
        if classifier['inputs'] != count or (classifier['kind'] == 'selection' and classification != 'port-lanes'):
            raise ValueError('Invalid classification network geometry')
    if (any(type(plan.get(k)) is not int for k in
            ('additional_read_latency', 'additional_write_latency', 'depth', 'stage_count')) or
            plan.get('additional_read_latency') != read_latency or
            plan.get('additional_write_latency') != write_latency or
            plan.get('depth') != max(read_latency, write_latency) or
            plan.get('stage_count') != sum(depths.values()) or
            ('write-eligibility' in boundaries and 'write-command' not in boundaries) or
            ('read-classification' in boundaries and 'bank-eligibility' not in boundaries) or
            ('read-initialization' in boundaries and 'bank-eligibility' not in boundaries) or
            type(initialization_terms) is not int or initialization_terms < 0 or
            ('read-initialization' in boundaries and initialization_terms == 0) or
            classification not in ('none', 'row-relations', 'port-lanes') or
            (('read-classification' in boundaries) != (classification != 'none')) or
            type(width) is not int or width <= 0 or
            type(connections) is not int or connections < 0 or
            type(groups) is not int or
            ('ram-response' in boundaries and (type(slots) is not int or slots <= 1 or groups < slots or groups % slots)) or
            ('ram-response' not in boundaries and groups != 0) or
            type(completion) is not bool or
            completion != (networks.get('write-command', {}).get('kind') == 'reduction') or
            (completion and 'write-eligibility' not in boundaries) or
            (not enabled and boundaries)):
        raise ValueError('Invalid memory pipeline boundaries')
    control = plan.get('stage_control')
    if not isinstance(control, dict):
        raise ValueError('Missing stage control pipeline identity')
    instances = control.get('scalar_instances')
    boundaries = control.get('boundaries')
    registered = boundaries == ['stage-control']
    if (not isinstance(instances, list) or
            any(type(n) is not int or n <= 0 for n in instances) or
            type(control.get('total_scalar_instances')) is not int or
            control['total_scalar_instances'] != sum(instances) or
            boundaries not in ([], ['stage-control']) or
            type(control.get('registered_start')) is not bool or
            control['registered_start'] is not registered or
            type(control.get('additional_launch_latency')) is not int or
            control['additional_launch_latency'] != _network(control.get('groups'), ('distribution',), len(instances)) or
            bool(control['additional_launch_latency']) != registered or
            (registered and (not enabled or len(instances) <= 1))):
        raise ValueError('Invalid stage control pipeline identity')
    skid_slots = plan.get('shared_requantize_skid_slots')
    if (type(skid_slots) is not int or skid_slots < 0 or
            (skid_slots and (not enabled or len(instances) < 2))):
        raise ValueError('Invalid shared requantization buffer identity')
    stages = plan.get('result_delivery')
    if not isinstance(stages, list) or len(stages) != len(instances):
        raise ValueError('Invalid result delivery pipeline identity')
    for index, (stage, count) in enumerate(zip(stages, instances)):
        if (not isinstance(stage, dict) or type(stage.get('stage')) is not int or
                stage['stage'] != index or stage.get('scalar_instances') != count or
                type(stage.get('scalar_instances')) is not int or
                not isinstance(stage.get('nodes'), list)):
            raise ValueError('Invalid result delivery pipeline identity')
        previous = -1
        latency = 0
        for node in stage['nodes']:
            if (not isinstance(node, dict) or type(node.get('node')) is not int or
                    node['node'] <= previous or not isinstance(node.get('pipeline'), dict)):
                raise ValueError('Invalid result delivery pipeline identity')
            previous = node['node']
            result = node['pipeline']
            width = result.get('data_width')
            boundaries = result.get('boundaries')
            selected = boundaries == ['requantize-output']
            # Validate emitted geometry/latency; selection remains Scala-owned.
            if (type(width) is not int or width <= 0 or
                    type(result.get('estimated_output_bits')) is not int or
                    result['estimated_output_bits'] != count * width or
                    boundaries not in ([], ['requantize-output']) or
                    type(result.get('additional_latency')) is not int or
                    result['additional_latency'] != _groups(result, count) or bool(result['additional_latency']) != selected or
                    (selected and (not enabled or count <= 1))):
                raise ValueError('Invalid result delivery pipeline identity')
            latency += result['additional_latency']
        if type(stage.get('additional_latency')) is not int or stage['additional_latency'] != latency:
            raise ValueError('Invalid result delivery pipeline identity')
    replay = plan.get('replay_delivery')
    if not isinstance(replay, list):
        raise ValueError('Invalid replay delivery pipeline identity')
    previous = -1
    for stage in replay:
        if (not isinstance(stage, dict) or type(stage.get('stage')) is not int or
                not previous < stage['stage'] < len(instances) or
                not isinstance(stage.get('pipeline'), dict)):
            raise ValueError('Invalid replay delivery pipeline identity')
        previous = stage['stage']
        entry = stage['pipeline']
        count, taps, width = (entry.get(k) for k in ('scalar_instances', 'taps', 'data_width'))
        selected = entry.get('boundaries') == ['conv-replay']
        local_latencies = [entry.get(k) for k in ('parameter_response_latency', 'snapshot_commit_latency')]
        selection = _network(entry.get('selection'), ('selection',), taps)
        broadcast = _network(entry.get('broadcast'), ('distribution',))
        snapshot = _network(entry.get('snapshot'), ('distribution',))
        parameters = _network(entry.get('parameters'), ('parallel',), count)
        latency = selection + broadcast - int(selected)
        if (any(type(n) is not int or n <= 0 for n in (count, taps, width)) or
                count != instances[previous] or
                type(entry.get('snapshot_bits')) is not int or entry['snapshot_bits'] != taps * width or
                type(entry.get('broadcast_bits')) is not int or entry['broadcast_bits'] != count * width or
                entry.get('boundaries') not in ([], ['conv-replay']) or
                type(entry.get('additional_latency')) is not int or
                bool(selection) != selected or bool(broadcast) != selected or
                entry['additional_latency'] != latency or
                type(entry.get('capacity')) is not int or entry['capacity'] != (latency + int(selected)) or
                type(entry.get('registered_ready')) is not bool or entry['registered_ready'] is not selected or
                any(type(n) is not int for n in local_latencies) or local_latencies != [parameters, snapshot] or
                (not enabled and any(local_latencies)) or
                (selected and (not enabled or count <= 1))):
            raise ValueError('Invalid replay delivery pipeline identity')
    operands = plan.get('operand_delivery')
    if not isinstance(operands, list):
        raise ValueError('Invalid paired Add operand identity')
    previous = -1
    for stage in operands:
        if (not isinstance(stage, dict) or type(stage.get('stage')) is not int or
                not previous < stage['stage'] < len(instances) or
                not isinstance(stage.get('pipeline'), dict)):
            raise ValueError('Invalid paired Add operand identity')
        previous = stage['stage']
        entry = stage['pipeline']
        count, primary, skip = (entry.get(k) for k in ('scalar_instances', 'primary_width', 'skip_width'))
        selected = entry.get('boundaries') == ['paired-add-operands']
        if (any(type(n) is not int or n <= 0 for n in (count, primary, skip)) or
                count != instances[previous] or
                type(entry.get('aggregate_input_bits')) is not int or
                entry['aggregate_input_bits'] != count * (primary + skip) or
                entry.get('boundaries') not in ([], ['paired-add-operands']) or
                type(entry.get('additional_latency')) is not int or
                entry['additional_latency'] != _groups(entry, count) or bool(entry['additional_latency']) != selected or
                (selected and (not enabled or count <= 1))):
            raise ValueError('Invalid paired Add operand identity')
    return {'memory_pipeline': plan}


def model_identity(model, artifacts=Path('artifacts')):
    metadata = artifacts / model / 'model.json'
    data = read_json(metadata)
    return {'model_sha256': sha256(metadata),
            'parameter_sha256': {p['file']: sha256(artifacts / model / p['file'])
                                 for p in data['parameters'].values()}}


def rtl_hashes(directory):
    return {p.relative_to(directory).as_posix(): sha256(p)
            for p in active_rtl_files(directory)}


def active_rtl_files(directory):
    """Use the selected board elaboration, excluding older standalone tops."""
    obsolete_tops = {'FPGATop.sv', 'ModelTop.sv'}
    return [p for p in sorted(directory.rglob('*')) if p.is_file() and
            p.suffix in ('.v', '.sv', '.vhd', '.vhdl') and p.name not in obsolete_tops]


def elaboration_sources():
    return {str(p): sha256(p) for p in sorted(Path('src/main').rglob('*')) if p.is_file()} | {
        str(p): sha256(p) for p in [Path('build.sbt'), *sorted(Path('project').glob('*'))]
        if p.is_file() and p.suffix in ('.sbt', '.scala', '.properties')}


def initialization_hashes(directory):
    files = {Path(name) for source in active_rtl_files(directory) if source.suffix in ('.v', '.sv')
             for name in re.findall(r'\.INIT_FILE\("([^"]+)"\)', source.read_text())}
    return {str(p): sha256(p) for p in sorted(files)}


def tcl_string(value):
    return '"' + ''.join('\\' + c if c in '\\"$[]' else c for c in str(value)) + '"'


def project_inputs(destination, settings):
    """Content identity shared by project creation, build, reopening and checks."""
    root = Path.cwd().resolve()
    if settings.get('CLEAN') == '1':
        from scripts.clean import clean_fpga
        clean_fpga(root, settings['BUILD_ROOT'])
        return
    for key in ('BUILD_ROOT', 'BUILD_DIR', 'RTL_DIR', 'PARAMETER_DIR', 'WRAPPER_DIR', 'XDC_DIR', 'ASYNC_IO_TCL'):
        if settings.get(key):
            settings[key] = Path(settings[key]).resolve().relative_to(root).as_posix()
    build_root = Path(settings['BUILD_ROOT']).resolve()
    relative = build_root.relative_to(root).parts if build_root.is_relative_to(root) else ()
    if not ((len(relative) > 1 and relative[0] == 'build') or
            (len(relative) > 2 and relative[:2] == ('vivado', 'build'))):
        raise ValueError(f'Build root must be a generated directory under build/ or vivado/: {build_root}')
    model = settings['MODEL']
    rtl = Path(settings['RTL_DIR'])
    identity = read_json(rtl / 'identity.json')
    expected = dict(model_identity(model), model=model, parallelism=int(settings['PARALLELISM']),
                    top=settings['TOP'], profile=settings['PROFILE'], clock_input_mhz=int(settings['CLOCK_INPUT_MHZ']),
                    clock_output_mhz=int(settings['CLOCK_OUTPUT_MHZ']), primitive=settings['CLOCK_PRIMITIVE'],
                    baud=int(settings['BAUD']), precision={
                        'requantize_fractional_bits': int(settings['REQUANTIZE']),
                        'softmax_fractional_bits': int(settings['SOFTMAX'])}, rtl_sha256=rtl_hashes(rtl))
    expected.update(pipeline_identity(rtl, settings.get('PIPELINING', '0') == '1'))
    expected['input_configuration'] = input_configuration(model, settings.get('INPUT_MODE', 'quantized'),
                                                         settings.get('INPUT_CONTRACT') or None)
    if read_json(rtl / 'input-config.json') != expected['input_configuration']:
        raise ValueError('Emitted input configuration differs from selected preprocessing')
    if identity != expected or settings['TOP'] + '.sv' not in expected['rtl_sha256']:
        raise ValueError(f'RTL identity differs from selected model/configuration: {rtl / "identity.json"}')
    paths = {rtl / 'input-config.json', rtl / 'identity.json', rtl / 'clock-output-hz.txt', Path('artifacts') / model / 'model.json'}
    if (rtl / 'memory-pipeline.json').exists():
        paths.add(rtl / 'memory-pipeline.json')
    paths.update(Path('artifacts') / model / p for p in expected['parameter_sha256'])
    active_sources = set(active_rtl_files(rtl))
    for directory, suffixes in ((rtl, {'.v', '.sv', '.vhd', '.vhdl', '.vh', '.svh'}),
                                (Path(settings['WRAPPER_DIR']), {'.v', '.sv', '.vhd', '.vhdl', '.vh', '.svh'}),
                                (Path(settings['XDC_DIR']), {'.xdc'}),
                                (Path('vivado/scripts'), {'.tcl'})):
        paths.update(p for p in directory.rglob('*') if p.is_file() and p.suffix.lower() in suffixes
                     and (directory != rtl or p.suffix not in {'.v', '.sv', '.vhd', '.vhdl'}
                          or p in active_sources))
    paths.add(Path(settings['ASYNC_IO_TCL']))
    paths.add(Path('vivado/sim/clock_board_tb.sv'))
    for source in list(paths):
        if source.suffix in ('.v', '.sv'):
            paths.update(Path(p) for p in re.findall(r'\.INIT_FILE\("([^"]+)"\)', source.read_text()))
    hashes = {}
    for path in sorted(paths):
        if not path.resolve().is_relative_to(root):
            raise ValueError(f'Project source must remain inside the repository: {path}')
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError(f'Missing/empty project source or initialization file: {path}')
        hashes[path.as_posix()] = sha256(path)
    signature = hashlib.sha256(json.dumps({'settings': settings, 'sha256': hashes}, sort_keys=True).encode()).hexdigest()
    destination.parent.mkdir(parents=True, exist_ok=True)
    build_root.mkdir(parents=True, exist_ok=True)
    (build_root / '.nn2hl-generated').write_text('Generated Vivado outputs; selected fpga-clean scope.\n')
    lines = [f'set ::repo_root [file normalize [file join [file dirname [info script]] {tcl_string(os.path.relpath(root, destination.parent))}]]',
             f'set ::project_signature {tcl_string(signature)}',
             f'set ::project_rtl_identity_sha256 {tcl_string(sha256(rtl / "identity.json"))}',
             'set ::project_settings [list ' + ' '.join(tcl_string(f'{k}={v}') for k, v in sorted(settings.items())) + ']',
             'set ::project_files [list ' + ' '.join(tcl_string(p) for p in hashes) + ']']
    destination.write_text('\n'.join(lines) + '\n')


def receipt_hashes(directory, check=False, expected=None):
    path = directory / 'build-receipt.txt'
    receipt = {}
    for line in path.read_text().splitlines():
        key, value = line.split('=', 1)
        if key in receipt:
            raise ValueError(f'Duplicate receipt key {key}: {path}')
        receipt[key] = value
    for key, value in (expected or {}).items():
        actual = receipt.get(key.lower(), '0' if key.lower() == 'pipelining' else None)
        if actual != str(value):
            raise ValueError(f'Build receipt selection mismatch: {key} expected={value} in {path}')
    bitstream = directory / receipt['bitstream_file']
    if bitstream.parent != directory or bitstream.suffix != '.bit':
        raise ValueError(f'Invalid receipt bitstream path: {bitstream}')
    hashes = {'bitstream_sha256': sha256(bitstream),
              'post_synth_sha256': sha256(directory / 'post_synth.dcp'),
              'post_route_sha256': sha256(directory / 'post_route.dcp')}
    if check:
        for key, value in hashes.items():
            if receipt.get(key) != value:
                raise ValueError(f'Completed build output hash mismatch: {key} in {path}')
    else:
        receipt.update(hashes)
        temporary = path.with_suffix('.tmp')
        temporary.write_text(''.join(f'{key}={value}\n' for key, value in receipt.items()))
        temporary.replace(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--model')
    parser.add_argument('--parallelism', type=int)
    parser.add_argument('--pipelining', choices=('0', '1'), default='0')
    parser.add_argument('--dualport', choices=('0', '1'), default='0')
    parser.add_argument('--rtl-dir', type=Path)
    parser.add_argument('--baud', type=int)
    parser.add_argument('--requantize', type=int)
    parser.add_argument('--softmax', type=int)
    parser.add_argument('--input-mode', default='quantized')
    parser.add_argument('--input-contract')
    parser.add_argument('--check', action='store_true')
    parser.add_argument('--project-inputs', type=Path)
    parser.add_argument('--settings', nargs='*')
    parser.add_argument('--receipt', type=Path)
    parser.add_argument('--verify-receipt', action='store_true')
    args = parser.parse_args()
    if args.receipt:
        expected = dict(value.split('=', 1) for value in (args.settings or []))
        if args.rtl_dir:
            if not args.model:
                parser.error('Receipt input validation requires --model with --rtl-dir')
            identity = read_json(args.rtl_dir / 'identity.json')
            config = input_configuration(args.model, args.input_mode, args.input_contract)
            if (identity.get('input_configuration') != config or
                    read_json(args.rtl_dir / 'input-config.json') != config or
                    any(identity.get(key) != value for key, value in model_identity(args.model).items())):
                raise ValueError('Programming identity differs from selected model/input configuration')
            expected['RTL_IDENTITY_SHA256'] = sha256(args.rtl_dir / 'identity.json')
        receipt_hashes(args.receipt, args.verify_receipt, expected)
        return
    if args.project_inputs:
        project_inputs(args.project_inputs, dict(value.split('=', 1) for value in args.settings))
        return
    if any(getattr(args, name) is None for name in ('model', 'parallelism', 'rtl_dir', 'baud', 'requantize', 'softmax')):
        parser.error('RTL identity requires --model, --parallelism, --rtl-dir, --baud, --requantize and --softmax')
    identity = dict(model_identity(args.model), model=args.model, parallelism=args.parallelism,
                    top='ShengtengMiniTop', profile='shengteng_mini', clock_input_mhz=50,
                    clock_output_mhz=100, primitive='PLL', baud=args.baud,
                    precision={'requantize_fractional_bits': args.requantize,
                               'softmax_fractional_bits': args.softmax},
                    rtl_sha256=rtl_hashes(args.rtl_dir))
    identity.update(pipeline_identity(args.rtl_dir, args.pipelining == '1'))
    identity['input_configuration'] = input_configuration(args.model, args.input_mode, args.input_contract)
    if read_json(args.rtl_dir / 'input-config.json') != identity['input_configuration']:
        raise ValueError('Emitted input configuration differs from selected preprocessing')
    if 'ShengtengMiniTop.sv' not in identity['rtl_sha256']:
        raise ValueError('Missing Mini RTL')
    stamp = args.rtl_dir / 'elaboration.json'
    elaboration = {'identity': identity, 'dual_port_activation': args.dualport == '1',
                   'source_sha256': elaboration_sources(),
                   'initialization_sha256': initialization_hashes(args.rtl_dir),
                   'clock_output_sha256': sha256(args.rtl_dir / 'clock-output-hz.txt')}
    if args.check:
        if read_json(args.rtl_dir / 'identity.json') != identity or read_json(stamp) != elaboration:
            raise SystemExit(1)
        return
    (args.rtl_dir / 'identity.json').write_text(json.dumps(identity, indent=2) + '\n')
    stamp.write_text(json.dumps(elaboration, indent=2) + '\n')


if __name__ == '__main__':
    main()
