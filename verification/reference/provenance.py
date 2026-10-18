"""Shared, standard-library-only reference identity checks for CI and Scala preflight."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys

from .graph import expand_nodes, node_directory


class ProvenanceError(RuntimeError):
    pass


def sha256(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def read_json(path):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f'duplicate JSON key {key!r}')
            result[key] = value
        return result
    return json.loads(Path(path).read_text(), object_pairs_hook=unique)


def vector_paths(model, count):
    """The generator and validator use the same expanded-node names and index encoding."""
    directories = [Path('.')]
    for node in expand_nodes(model):
        directory = node_directory(Path('.'), node['name'])
        if directory in directories or directory == Path('nodes') or '..' in directory.parts:
            raise ValueError(f'duplicate or empty sanitized node directory: {node["name"]!r} -> {directory}')
        directories.append(directory)
    return (directory / f'{kind}_{index:03d}.hex'
            for directory in directories for index in range(count) for kind in ('input', 'output'))


def validate_references(name, source, tests, precision, directory=None, artifacts=Path('artifacts'),
                        allow_legacy=False):
    directory = Path(directory) if directory is not None else (
        Path('verification/vectors') / ('onnx' if source == 'onnx' else '') / name)
    artifacts = Path(artifacts)
    manifest_path = directory / 'reference.json'

    def fail(condition, artifact, expected, observed, index='all'):
        def describe(value):
            text = repr(value)
            return text if len(text) <= 1800 else text[:1800] + '... (truncated)'
        raise ProvenanceError(f'Reference provenance: model={name} source={source} index={index} '
                              f'artifact={artifact} condition={condition} '
                              f'expected={describe(expected)} observed={describe(observed)}')

    def equal(condition, artifact, expected, observed, index='all'):
        if expected != observed:
            fail(condition, artifact, expected, observed, index)

    def load(path):
        try:
            value = read_json(path)
            if not isinstance(value, dict):
                raise ValueError('expected a JSON object')
            return value
        except (OSError, ValueError) as error:
            fail('read JSON', path, 'readable JSON with unique keys', str(error))

    checked_hashes = {}

    def digest(path, index='all'):
        path = Path(path)
        identity = path.resolve()
        if identity not in checked_hashes:
            if not path.is_file() or path.stat().st_size == 0:
                fail('missing/empty file', path, 'nonempty regular file', 'missing or empty', index)
            checked_hashes[identity] = sha256(path)
        return checked_hashes[identity]

    if source not in ('integer', 'onnx') or type(tests) is not int or tests <= 0:
        fail('request', directory, 'source=integer|onnx and positive test count', (source, tests))
    if (directory / '.reference-in-progress').exists():
        fail('generation incomplete', directory / '.reference-in-progress', 'completed generation',
             'in-progress marker; preserve evidence and rerun reference generation')
    metadata = artifacts / name / 'model.json'
    model = load(metadata)
    manifest = load(manifest_path) if manifest_path.exists() else {}
    version = manifest.get('schema_version', 1)
    if type(version) is not int or version not in (1, 2):
        fail('schema_version', manifest_path, '1 (legacy) or 2', version)
    required = ('schema_version', 'model', 'reference_source', 'node_reference_source', 'tests',
                'precision', 'model_sha256', 'onnx_sha256', 'parameter_sha256',
                'onnxruntime_graph_optimization', 'test_indices', 'vector_sha256')
    if version == 2:
        required += ('input_shape', 'output_shape', 'input_quantization', 'output_quantization',
                     'integer_output_tensor', 'onnx_output')
    missing = [key for key in required if key not in manifest]
    if version == 1 and 'schema_version' in manifest:
        missing.append('schema_version=2')
    if missing and (not allow_legacy or version == 2):
        fail('incomplete manifest', manifest_path, list(required),
             f'missing {missing}; regenerate references, or explicitly opt in to UNVERIFIED legacy data')
    if missing and source == 'onnx':
        # Never guess an ONNX source/policy or artifact identity, even in compatibility mode.
        mandatory = set(required) - {'schema_version', 'test_indices', 'vector_sha256'}
        absent = sorted(mandatory - manifest.keys())
        if absent:
            fail('ONNX legacy source separation', manifest_path, 'explicit source/policy and artifact identities', absent)

    for key, value in {'model': name, 'reference_source': source, 'node_reference_source': 'integer',
                       'precision': precision, 'onnxruntime_graph_optimization': 'ORT_DISABLE_ALL'}.items():
        if key in manifest:
            equal(key, manifest_path, value, manifest[key])
    count = manifest.get('tests', tests)
    if type(count) is not int or count <= 0 or tests > count:
        fail('requested indices', manifest_path, f'indices 0..{tests-1} in positive manifest count', count,
             count if type(count) is int and count > 0 else 'all')
    if 'test_indices' in manifest:
        indices = manifest['test_indices']
        if (not isinstance(indices, list) or len(indices) != count or
                any(type(value) is not int or value != index for index, value in enumerate(indices))):
            fail('test_indices (duplicates/gaps forbidden)', manifest_path,
                 f'consecutive indices 0..{count-1}', indices)

    for key, path in [('model_sha256', metadata), ('onnx_sha256', artifacts / (name + '.onnx'))]:
        actual = digest(path)
        if key in manifest:
            equal(key, path, manifest[key], actual)
    if version == 2:
        # Hashes bind the files; tensor metadata must describe those same files.
        # Keep this preflight standard-library-only for Scala consumers.
        try:
            input_info, = model['inputs']
            output_info, = model['outputs']
            identities = {
                'input_shape': input_info['shape'], 'output_shape': output_info['shape'],
                'input_quantization': model['quantization'][input_info['name']],
                'output_quantization': model['quantization'][output_info['tensor']],
                'integer_output_tensor': output_info['tensor'], 'onnx_output': output_info['name'],
            }
        except (KeyError, TypeError, ValueError) as error:
            fail('model I/O metadata', metadata, 'one quantized input and output', str(error))
        for key, expected in identities.items():
            observed = manifest[key]
            if key.endswith('_shape'):
                if (not isinstance(observed, list) or not observed or
                        any(type(dimension) is not int or dimension <= 0 for dimension in observed)):
                    fail(key, manifest_path, 'positive integer dimensions', observed)
            elif key.endswith('_quantization'):
                if (not isinstance(observed, dict) or
                        type(observed.get('scale')) not in (int, float) or
                        type(observed.get('zero_point')) is not int):
                    fail(key, manifest_path, 'quantization with numeric scale and integer zero_point', observed)
            equal(key, manifest_path, expected, observed)
    parameters = {}
    if not isinstance(model.get('parameters'), dict):
        fail('parameter metadata', metadata, 'parameters object', model.get('parameters'))
    for parameter in model['parameters'].values():
        if not isinstance(parameter, dict) or not isinstance(parameter.get('file'), str):
            fail('parameter metadata', metadata, 'parameter with file name', parameter)
        parameters[parameter['file']] = digest(artifacts / name / parameter['file'])
    if 'parameter_sha256' in manifest:
        recorded = manifest['parameter_sha256']
        if not isinstance(recorded, dict):
            fail('parameter_sha256', manifest_path, 'file-to-SHA256 object', recorded)
        equal('parameter file set', manifest_path, sorted(parameters), sorted(recorded))
        for filename, actual in parameters.items():
            equal('parameter_sha256', artifacts / name / filename, recorded[filename], actual)

    try:
        requested_paths = vector_paths(model, count)
    except (ValueError, TypeError, KeyError) as error:
        fail('expanded-node layout', metadata, 'valid unique expanded node directories', str(error))
    actual = {p.relative_to(directory).as_posix() for p in directory.rglob('*.hex')}
    # Stream the declared cohort: a corrupted huge count fails at its first
    # missing file rather than allocating a count-sized list before validation.
    paths = []
    expected = set()
    for relative in requested_paths:
        if relative.as_posix() not in actual:
            fail('vector file set (missing/stale/duplicate index)', directory / relative,
                 'present', 'missing', int(relative.stem.split('_')[-1]))
        paths.append(relative)
        expected.add(relative.as_posix())
    # This also rejects input_0.hex/input_0000.hex aliases and stale node directories.
    if expected != actual:
        difference = sorted(expected ^ actual)[0]
        match = re.search(r'_(\d+)\.hex$', difference)
        fail('vector file set (missing/stale/duplicate index)', directory / difference,
             'present' if difference in expected else 'absent from manifest cohort',
             'missing' if difference in expected else 'unexpected file', int(match[1]) if match else 'all')
    expected_dirs = {p.parent.as_posix() for p in paths if p.parent != Path('.')}
    actual_dirs = {p.relative_to(directory).as_posix() for p in (directory / 'nodes').iterdir()
                   if p.is_dir()} if (directory / 'nodes').exists() else set()
    equal('node directory set', directory / 'nodes', sorted(expected_dirs), sorted(actual_dirs))
    hashes = manifest.get('vector_sha256')
    if 'vector_sha256' in manifest:
        if not isinstance(hashes, dict):
            fail('vector_sha256', manifest_path, 'relative-path-to-SHA256 object', hashes)
        if expected != set(hashes):
            relative = sorted(expected ^ set(hashes))[0]
            match = re.search(r'_(\d+)\.hex$', relative)
            fail(f'vector digest file set: {relative}', manifest_path,
                 'digest present' if relative in expected else 'no stale digest',
                 'missing digest' if relative in expected else 'unexpected digest',
                 int(match[1]) if match else 'all')
    for relative in paths:
        index = int(relative.stem.split('_')[-1])
        actual_hash = digest(directory / relative, index)
        if hashes is not None:
            equal('vector_sha256', directory / relative, hashes[relative.as_posix()], actual_hash, index)
    return {'status': 'UNVERIFIED legacy compatibility' if missing else 'provenance-validated',
            'model': name, 'reference_source': source, 'node_reference_source': 'integer',
            'requested_indices': list(range(tests)), 'missing_guarantees': missing,
            'manifest': str(manifest_path), 'expanded_nodes': len(expand_nodes(model)),
            'hashed_files': len(checked_hashes)}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--model', required=True)
    parser.add_argument('--source', choices=('integer', 'onnx'), default='integer')
    parser.add_argument('--tests', type=int, required=True)
    parser.add_argument('--directory', type=Path)
    parser.add_argument('--artifacts', type=Path, default=Path('artifacts'))
    parser.add_argument('--requantize-fractional-bits', type=int, default=32)
    parser.add_argument('--softmax-fractional-bits', type=int, default=24)
    parser.add_argument('--allow-legacy', action='store_true')
    args = parser.parse_args(argv)
    try:
        result = validate_references(args.model, args.source, args.tests,
            {'requantize_fractional_bits': args.requantize_fractional_bits,
             'softmax_fractional_bits': args.softmax_fractional_bits},
            args.directory, args.artifacts, args.allow_legacy)
    except ProvenanceError as error:
        print(error, file=sys.stderr)
        return 2
    print(json.dumps(result, sort_keys=True))
    return 0


if __name__ == '__main__':
    sys.exit(main())
