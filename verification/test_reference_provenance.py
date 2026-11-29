"""Reference integrity checks use temporary files and no numerical runtime or training."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from verification.reference import provenance as p


class ReferenceProvenanceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.artifacts = self.root / 'artifacts'
        self.name = 'fixture_int8'
        self.directory = self.root / 'integer' / self.name
        self.directory.mkdir(parents=True)
        self.model_dir = self.artifacts / self.name
        self.model_dir.mkdir(parents=True)
        quantization = {'scale': 0.25, 'zero_point': 0, 'type': 'int8'}
        self.model = {'inputs': [{'name': 'input', 'shape': [1, 2]}],
                      'outputs': [{'name': 'output', 'tensor': 'flat', 'shape': [1, 2]}],
                      'quantization': {'input': quantization, 'flat': quantization},
                      'parameters': {'w': {'file': 'weight.hex'}},
                      'nodes': [{'name': '/view', 'type': 'Flatten', 'input': 'input', 'output': 'flat'}]}
        self.metadata = self.model_dir / 'model.json'
        self.metadata.write_text(json.dumps(self.model))
        self.onnx = self.artifacts / (self.name + '.onnx')
        self.onnx.write_bytes(b'opaque ONNX identity fixture')
        self.weight = self.model_dir / 'weight.hex'
        self.weight.write_text('01\n')
        self.precision = {'requantize_fractional_bits': 32, 'softmax_fractional_bits': 24}
        for path in p.vector_paths(self.model, 2):
            target = self.directory / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text('01\n02\n')
        self.manifest_path = self.directory / 'reference.json'
        self.manifest = {'schema_version': 2, 'test_indices': [0, 1], 'tests': 2,
            'model': self.name, 'reference_source': 'integer', 'node_reference_source': 'integer',
            'input_shape': [1, 2], 'output_shape': [1, 2],
            'input_quantization': quantization, 'output_quantization': quantization,
            'integer_output_tensor': 'flat', 'onnx_output': 'output',
            'precision': self.precision, 'onnxruntime_graph_optimization': 'ORT_DISABLE_ALL',
            'model_sha256': p.sha256(self.metadata), 'onnx_sha256': p.sha256(self.onnx),
            'parameter_sha256': {'weight.hex': p.sha256(self.weight)},
            'vector_sha256': {path.as_posix(): p.sha256(self.directory / path)
                              for path in p.vector_paths(self.model, 2)}}
        self.save()

    def save(self):
        self.manifest_path.write_text(json.dumps(self.manifest))

    def validate(self, **kwargs):
        return p.validate_references(self.name, kwargs.pop('source', 'integer'), kwargs.pop('tests', 2),
            kwargs.pop('precision', self.precision), self.directory, self.artifacts, **kwargs)

    def test_valid_manifest_all_nodes_and_exact_prefix_with_each_file_hashed_once(self):
        with patch.object(p, 'sha256', wraps=p.sha256) as digest:
            result = self.validate(tests=1)
        self.assertEqual(result['status'], 'provenance-validated')
        self.assertEqual(result['requested_indices'], [0])
        self.assertEqual(result['expanded_nodes'], 1)
        paths = [call.args[0] for call in digest.call_args_list]
        self.assertEqual(len(paths), len(set(paths)))
        self.assertEqual(result['hashed_files'], 11)

    def test_v2_requires_tensor_metadata_even_with_legacy_opt_in(self):
        for key in ('input_shape', 'output_shape', 'input_quantization', 'output_quantization',
                    'integer_output_tensor', 'onnx_output'):
            original = self.manifest.pop(key)
            self.save()
            for legacy in (False, True):
                with self.subTest(key=key, legacy=legacy):
                    with self.assertRaisesRegex(p.ProvenanceError, 'incomplete manifest'):
                        self.validate(allow_legacy=legacy)
            self.manifest[key] = original
        self.save()

    def test_v2_tensor_metadata_must_match_hashed_model(self):
        for key, wrong in (
                ('input_shape', [2, 1]), ('output_shape', [2, 1]),
                ('input_shape', [True, 2]), ('output_shape', '1,2'),
                ('input_quantization', {'scale': 0.5, 'zero_point': 0, 'type': 'int8'}),
                ('output_quantization', {'scale': 0.25, 'zero_point': 1, 'type': 'int8'}),
                ('input_quantization', None),
                ('output_quantization', {'scale': 0.25, 'zero_point': False, 'type': 'int8'}),
                ('integer_output_tensor', 'other'), ('onnx_output', 'other')):
            original = self.manifest[key]
            self.manifest[key] = wrong
            self.save()
            for legacy in (False, True):
                with self.subTest(key=key, wrong=wrong, legacy=legacy):
                    with self.assertRaisesRegex(p.ProvenanceError, key):
                        self.validate(allow_legacy=legacy)
            self.manifest[key] = original
        self.save()

    def test_changed_parameters_identify_expected_observed_and_artifact(self):
        before = p.sha256(self.weight)
        self.weight.write_text('02\n')
        with self.assertRaises(p.ProvenanceError) as error:
            self.validate(allow_legacy=True)
        for text in ('model=fixture_int8', 'index=all', str(self.weight), 'parameter_sha256',
                     before, p.sha256(self.weight), 'expected=', 'observed='):
            self.assertIn(text, str(error.exception))

    def test_changed_model_and_onnx_identity_are_rejected(self):
        for path in (self.metadata, self.onnx):
            original = path.read_bytes()
            path.write_bytes(original + b' ')
            with self.assertRaisesRegex(p.ProvenanceError, str(path)):
                self.validate()
            path.write_bytes(original)

    def test_precision_and_sources_must_match_even_with_legacy_opt_in(self):
        for key, wrong in [('precision', {'requantize_fractional_bits': 16, 'softmax_fractional_bits': 24}),
                           ('reference_source', 'onnx'), ('node_reference_source', 'onnx'),
                           ('model', 'another_model'), ('onnxruntime_graph_optimization', 'ORT_ENABLE_ALL')]:
            original = self.manifest[key]
            self.manifest[key] = wrong
            self.save()
            with self.assertRaisesRegex(p.ProvenanceError, key):
                self.validate(allow_legacy=True)
            self.manifest[key] = original
        self.save()

    def test_missing_empty_or_modified_vector_is_rejected_before_simulation(self):
        for relative in ('input_000.hex', 'nodes/view/output_001.hex'):
            path = self.directory / relative
            original = path.read_bytes()
            for contents in (None, b'', b'FF\n02\n'):
                if contents is None:
                    path.unlink()
                else:
                    path.write_bytes(contents)
                with self.assertRaises(p.ProvenanceError) as error:
                    self.validate()
                self.assertIn(relative, str(error.exception))
                self.assertIn('index=', str(error.exception))
                path.write_bytes(original)

    def test_exact_indices_reject_stale_aliases_and_missing_zero_instead_of_selecting_one(self):
        for name in ('input_002.hex', 'input_0.hex', 'input_0000.hex', 'output_002.hex'):
            path = self.directory / name
            path.write_text('01\n02\n')
            with self.assertRaisesRegex(p.ProvenanceError, 'missing/stale/duplicate index'):
                self.validate(tests=1)
            path.unlink()
        (self.directory / 'input_000.hex').unlink()
        with self.assertRaisesRegex(p.ProvenanceError, 'index=0'):
            self.validate(tests=1)

    def test_manifest_indices_reject_duplicates_gaps_and_out_of_range_requests(self):
        for indices in ([0, 0], [1, 2], [0, True]):
            self.manifest['test_indices'] = indices
            self.save()
            with self.assertRaisesRegex(p.ProvenanceError, 'test_indices'):
                self.validate()
        self.manifest['test_indices'] = [0, 1]
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'index=2'):
            self.validate(tests=3)

    def test_corrupted_huge_cohort_count_fails_without_count_sized_allocation(self):
        self.manifest['tests'] = 10**12
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'test_indices'):
            self.validate(tests=1)
        for key in ('schema_version', 'test_indices', 'vector_sha256'):
            self.manifest.pop(key)
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'index=2'):
            self.validate(tests=1, allow_legacy=True)

    def test_duplicate_json_keys_invalid_digest_map_and_unknown_schema_fail(self):
        original = self.manifest_path.read_text()
        self.manifest_path.write_text(original[:-1] + ', "tests": 2}')
        with self.assertRaisesRegex(p.ProvenanceError, 'duplicate JSON key'):
            self.validate()
        self.save()
        self.manifest['vector_sha256'] = None
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'vector_sha256'):
            self.validate(allow_legacy=True)
        self.manifest['schema_version'] = 99
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'schema_version'):
            self.validate(allow_legacy=True)

    def test_missing_vector_digest_identifies_the_relative_file_and_index(self):
        del self.manifest['vector_sha256']['nodes/view/output_001.hex']
        self.save()
        with self.assertRaises(p.ProvenanceError) as error:
            self.validate()
        for detail in ('index=1', 'nodes/view/output_001.hex', 'missing digest', 'reference.json'):
            self.assertIn(detail, str(error.exception))

    def test_legacy_requires_explicit_opt_in_and_never_claims_full_provenance(self):
        for key in ('schema_version', 'test_indices', 'vector_sha256'):
            self.manifest.pop(key)
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'incomplete manifest'):
            self.validate()
        result = self.validate(allow_legacy=True)
        self.assertIn('UNVERIFIED', result['status'])
        self.assertIn('vector_sha256', result['missing_guarantees'])
        self.weight.write_text('03\n')
        with self.assertRaisesRegex(p.ProvenanceError, 'parameter_sha256'):
            self.validate(allow_legacy=True)

    def test_manifest_free_integer_compatibility_does_not_guess_onnx_source(self):
        self.manifest_path.unlink()
        self.assertIn('UNVERIFIED', self.validate(allow_legacy=True)['status'])
        with self.assertRaisesRegex(p.ProvenanceError, 'ONNX legacy source separation'):
            self.validate(source='onnx', allow_legacy=True)

    def test_onnx_mode_requires_its_own_manifest_and_keeps_integer_nodes(self):
        with self.assertRaisesRegex(p.ProvenanceError, 'reference_source'):
            self.validate(source='onnx')
        self.manifest['reference_source'] = 'onnx'
        self.save()
        self.assertEqual(self.validate(source='onnx')['node_reference_source'], 'integer')
        self.manifest['node_reference_source'] = 'onnx'
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'node_reference_source'):
            self.validate(source='onnx')

    def test_onnx_legacy_requires_explicit_identity_even_when_vector_hashes_are_unavailable(self):
        self.manifest['reference_source'] = 'onnx'
        for key in ('schema_version', 'test_indices', 'vector_sha256'):
            self.manifest.pop(key)
        self.save()
        self.assertIn('UNVERIFIED', self.validate(source='onnx', allow_legacy=True)['status'])
        del self.manifest['onnx_sha256']
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'ONNX legacy source separation'):
            self.validate(source='onnx', allow_legacy=True)

    def test_malformed_parameter_metadata_and_missing_artifact_are_actionable(self):
        self.onnx.unlink()
        with self.assertRaisesRegex(p.ProvenanceError, 'missing/empty file'):
            self.validate()
        self.onnx.write_bytes(b'opaque ONNX identity fixture')
        self.model['parameters'] = {'broken': {}}
        self.metadata.write_text(json.dumps(self.model))
        self.manifest['model_sha256'] = p.sha256(self.metadata)
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'parameter metadata'):
            self.validate()

    def test_incomplete_generation_or_declared_v2_cannot_use_legacy_escape(self):
        marker = self.directory / '.reference-in-progress'
        marker.write_text('interrupted')
        with self.assertRaisesRegex(p.ProvenanceError, 'generation incomplete'):
            self.validate(allow_legacy=True)
        marker.unlink()
        del self.manifest['vector_sha256']
        self.save()
        with self.assertRaisesRegex(p.ProvenanceError, 'incomplete manifest'):
            self.validate(allow_legacy=True)

    def test_sanitized_node_collisions_are_rejected(self):
        self.model['nodes'].append({'name': '_view', 'type': 'Flatten', 'input': 'input', 'output': 'other'})
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            p.vector_paths(self.model, 2)

    def test_cli_needs_only_python_standard_library(self):
        command = [sys.executable, '-S', '-B', '-m', 'verification.reference.provenance',
                   '--model', self.name, '--tests', '2', '--directory', str(self.directory),
                   '--artifacts', str(self.artifacts)]
        result = subprocess.run(command, capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)['status'], 'provenance-validated')
        self.weight.unlink()
        result = subprocess.run(command, capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 2)
        self.assertIn(str(self.weight), result.stderr)
