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
            plan = dict(version=8, enabled=True, depth=4, stage_count=6, registered_write_completion=True, read_classification_format="port-lanes",
                        additional_read_latency=4, additional_write_latency=2,
                        slots=4, data_width=8, ram_response_data_groups=4, estimated_response_connections=16384,
                        boundaries=['read-classification', 'bank-eligibility', 'write-eligibility', 'write-command', 'ram-response', 'response-delivery'],
                        stage_control=dict(scalar_instances=[32]*5+[10, 1], total_scalar_instances=171,
                                           boundaries=['stage-control'], additional_launch_latency=1,
                                           registered_start=True))
            (root / 'memory-pipeline.json').write_text(json.dumps(plan))
            self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': plan})
            with self.assertRaises(ValueError):
                pipeline_identity(root, False)
            for fmt in ("port-lanes", "row-relations"):
                variant = plan | dict(read_classification_format=fmt)
                (root / 'memory-pipeline.json').write_text(json.dumps(variant))
                self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': variant})
            for patch in (dict(version=7), dict(version=6), dict(depth=1), dict(enabled=False),
                          dict(additional_write_latency=0), dict(additional_read_latency=1),
                          dict(stage_count=2), dict(boundaries=['write-command', 'write-command']),
                          dict(boundaries=['unknown']), dict(boundaries=None),
                          dict(registered_write_completion=None), dict(registered_write_completion=1),
                          dict(read_classification_format=None), dict(read_classification_format="unknown"),
                          dict(read_classification_format="none"),
                          dict(ram_response_data_groups=0), dict(ram_response_data_groups=2),
                          dict(ram_response_data_groups=True), dict(slots=1),
                          dict(data_width=0), dict(data_width=True), dict(estimated_response_connections=-1)):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | patch))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)
            for boundaries in ([], ['bank-eligibility', 'write-command'], ['response-delivery']):
                read_latency = int('bank-eligibility' in boundaries) + int('response-delivery' in boundaries)
                write_latency = int('write-command' in boundaries)
                selected = plan | dict(boundaries=boundaries, stage_count=len(boundaries),
                                       registered_write_completion=False, read_classification_format="none",
                                       ram_response_data_groups=0,
                                       additional_read_latency=read_latency,
                                       additional_write_latency=write_latency,
                                       depth=max(read_latency, write_latency))
                (root / 'memory-pipeline.json').write_text(json.dumps(selected))
                self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': selected})
            capture_only = selected | dict(boundaries=['ram-response'], stage_count=1,
                                           additional_read_latency=1, additional_write_latency=0,
                                           depth=1, ram_response_data_groups=4)
            (root / 'memory-pipeline.json').write_text(json.dumps(capture_only))
            self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': capture_only})
            for patch in (dict(scalar_instances=None), dict(scalar_instances=[True]),
                          dict(scalar_instances=[0]), dict(total_scalar_instances=True),
                          dict(total_scalar_instances=170), dict(boundaries=['unknown']),
                          dict(boundaries=[]), dict(registered_start=False),
                          dict(registered_start=1), dict(additional_launch_latency=True),
                          dict(additional_launch_latency=0)):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | dict(stage_control=plan['stage_control'] | patch)))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)
            for control in (None, {}):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | dict(stage_control=control)))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)
            for instances in ([], [16]*5+[10, 1]):
                control = dict(scalar_instances=instances, total_scalar_instances=sum(instances),
                               boundaries=[], additional_launch_latency=0, registered_start=False)
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | dict(stage_control=control)))
                self.assertEqual(pipeline_identity(root, True)['memory_pipeline']['stage_control'], control)

    def test_legacy_receipt_can_only_represent_disabled_pipelining(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ('image.bit', 'post_synth.dcp', 'post_route.dcp'):
                (root / name).write_bytes(b'fixture')
            (root / 'build-receipt.txt').write_text('bitstream_file=image.bit\n')
            receipt_hashes(root, expected={'PIPELINING': '0'})
            with self.assertRaisesRegex(ValueError, 'selection mismatch'):
                receipt_hashes(root, expected={'PIPELINING': '1'})
