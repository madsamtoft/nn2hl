import json
from pathlib import Path
import tempfile
import unittest
from scripts.fpga_identity import pipeline_identity, receipt_hashes


class MemoryPipelineIdentityTest(unittest.TestCase):
    def test_pipeline_identity_is_bound_to_emitted_selection(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.assertEqual(pipeline_identity(root, False), {})
            with self.assertRaises(FileNotFoundError):
                pipeline_identity(root, True)
            plan = dict(version=2, enabled=True, depth=1, additional_read_latency=1, boundaries=['bank-eligibility'])
            (root / 'memory-pipeline.json').write_text(json.dumps(plan))
            self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': plan})
            with self.assertRaises(ValueError):
                pipeline_identity(root, False)
            for patch in (dict(version=1), dict(depth=2), dict(enabled=False)):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | patch))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)

    def test_legacy_receipt_can_only_represent_disabled_pipelining(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ('image.bit', 'post_synth.dcp', 'post_route.dcp'):
                (root / name).write_bytes(b'fixture')
            (root / 'build-receipt.txt').write_text('bitstream_file=image.bit\n')
            receipt_hashes(root, expected={'PIPELINING': '0'})
            with self.assertRaisesRegex(ValueError, 'selection mismatch'):
                receipt_hashes(root, expected={'PIPELINING': '1'})
