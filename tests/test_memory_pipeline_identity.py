import json
from pathlib import Path
import tempfile
import unittest
from scripts.fpga_identity import pipeline_identity, receipt_hashes


def network(kind='bypass', inputs=0, radix=0, *levels):
    return dict(kind=kind, inputs=inputs, radix=radix, levels=list(levels), depth=len(levels))


class MemoryPipelineIdentityTest(unittest.TestCase):
    @staticmethod
    def mask_control(local=True, eligibility=True):
        return dict(ownership='local-valid' if local else ('slot-prepared' if eligibility else 'none'),
                    local_groups=128 if local else 0, exclusion_lanes_per_group=16 if local else 0,
                    reused_valid_bits=128 if local else 0, additional_register_bits=0, additional_latency=0)

    @staticmethod
    def plan():
        plan = dict(version=32, shared_requantize_skid_slots=0, architecture=dict(
                    write=network("parallel", 32, 16, 2), control=network("distribution", 4, 8, 4),
                    fabric_write_latency=1, fabric_write_capacity=2,
                    registered_write_admission=True, control_group_size=8, local_control_latency=1),
                    write_candidate_refill_interval=3, conv_result_addresses_in_logic=True, enabled=True, depth=5, stage_count=11, registered_write_completion=True, registered_read_admission=True, read_classification_format="port-lanes",
                    additional_read_latency=5, additional_write_latency=3, estimated_read_initialization_terms=1920,
                    lanes=32, banks=16, slots=4, data_width=8, ram_response_data_groups=4, estimated_response_connections=16384,
                    candidate_mask_control=MemoryPipelineIdentityTest.mask_control(),
                    boundaries=['read-initialization', 'read-classification', 'bank-eligibility', 'write-eligibility', 'write-command', 'ram-response', 'response-delivery'],
                    read_schedule=dict(representative_distribution=network('distribution', 2, 8, 2),
                                       preparation_depth=1, tag_overlap=1, completion_from_issue=True, completion_alignment=1),
                    structures={
                        'read-initialization': network('parallel', 32, 8, 4),
                        'read-classification': network('selection', 16, 8, 2, 1),
                        'bank-eligibility': network('selection', 16, 8, 2, 1),
                        'write-eligibility': network('selection', 16, 8, 2, 1),
                        'write-command': network('reduction', 32, 64, 1),
                        'ram-response': network('distribution', 4, 8, 4),
                        'response-delivery': network('reduction', 32, 8, 4, 1)},
                    stage_control=dict(groups=network('distribution', 7, 128, 7), scalar_instances=[32]*5+[10, 1], total_scalar_instances=171,
                                       boundaries=['stage-control'], additional_launch_latency=1,
                                       registered_start=True))
        plan['result_delivery'] = [dict(stage=i, scalar_instances=n, nodes=[], additional_latency=0)
                                   for i, n in enumerate(plan['stage_control']['scalar_instances'])]
        plan['replay_delivery'] = []
        plan['operand_delivery'] = []
        return plan

    def test_architectural_delivery_requires_coherent_capacity_latency_and_control_identity(self):
        plan = self.plan()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for patch in (dict(fabric_write_capacity=1), dict(fabric_write_latency=2),
                          dict(registered_write_admission=False), dict(control_group_size=4),
                          dict(local_control_latency=0), dict(local_control_latency=True),
                          dict(registered_write_admission=1)):
                changed = plan | dict(architecture=plan['architecture'] | patch)
                (root / 'memory-pipeline.json').write_text(json.dumps(changed))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)
            changed = dict(plan)
            del changed['architecture']
            (root / 'memory-pipeline.json').write_text(json.dumps(changed))
            with self.assertRaises(ValueError):
                pipeline_identity(root, True)

    def test_pipeline_identity_is_bound_to_emitted_selection(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.assertEqual(pipeline_identity(root, False), {})
            with self.assertRaises(FileNotFoundError):
                pipeline_identity(root, True)
            plan = self.plan()
            (root / 'memory-pipeline.json').write_text(json.dumps(plan))
            self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': plan})
            with self.assertRaises(ValueError):
                pipeline_identity(root, False)
            for fmt in ("port-lanes", "row-relations"):
                structures = plan['structures'].copy()
                if fmt == "row-relations":
                    structures['read-classification'] = network('parallel', 32, 16, 2)
                classification_depth = structures['read-classification']['depth']
                variant = plan | dict(read_classification_format=fmt, structures=structures,
                                      stage_count=9 + classification_depth,
                                      read_schedule=plan['read_schedule'] | dict(tag_overlap=classification_depth - 1),
                                      candidate_mask_control=self.mask_control(local=True))
                (root / 'memory-pipeline.json').write_text(json.dumps(variant))
                self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': variant})
            for patch in (dict(version=31), dict(version=30), dict(read_schedule=None), dict(banks=None),
                          dict(read_schedule=plan['read_schedule'] | dict(preparation_depth=2)),
                          dict(read_schedule=plan['read_schedule'] | dict(completion_from_issue=False)),
                          dict(read_schedule=plan['read_schedule'] | dict(tag_overlap=0)),
                          dict(read_schedule=plan['read_schedule'] | dict(completion_alignment=True)),
                          dict(read_schedule=plan['read_schedule'] | dict(completion_alignment=0)),
                          dict(read_schedule=plan['read_schedule'] | dict(representative_distribution=network())),
                          dict(version=29), dict(structures={}), dict(structures=None),
                          dict(structures=plan['structures'] | {'bank-eligibility': network('selection', 16, 8, 3, 1)}),
                          dict(structures=plan['structures'] | {'response-delivery': network('reduction', 32, 8, 4, 2)}),
                          dict(version=28), dict(shared_requantize_skid_slots=-1),
                          dict(shared_requantize_skid_slots=True), dict(version=27), dict(version=26), dict(write_candidate_refill_interval=None),
                          dict(write_candidate_refill_interval=True), dict(write_candidate_refill_interval=1), dict(version=23), dict(version=19), dict(registered_read_admission=False), dict(registered_read_admission=None), dict(registered_read_admission=1), dict(version=15), dict(version=14), dict(version=13), dict(version=12), dict(version=11), dict(version=10), dict(version=9), dict(version=8), dict(version=7), dict(version=6), dict(depth=1), dict(enabled=False),
                          dict(additional_write_latency=0), dict(additional_read_latency=1),
                          dict(stage_count=2), dict(boundaries=['write-command', 'write-command']),
                          dict(boundaries=['unknown']), dict(boundaries=None),
                          dict(registered_write_completion=None), dict(registered_write_completion=1),
                          dict(read_classification_format=None), dict(read_classification_format="unknown"),
                          dict(read_classification_format="none"),
                          dict(ram_response_data_groups=0), dict(ram_response_data_groups=2),
                          dict(ram_response_data_groups=True), dict(slots=1),
                          dict(data_width=0), dict(data_width=True), dict(estimated_response_connections=-1),
                          dict(estimated_read_initialization_terms=-1), dict(estimated_read_initialization_terms=True),
                          dict(estimated_read_initialization_terms=None), dict(estimated_read_initialization_terms=0)):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | patch))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)
            for boundaries in ([], ['bank-eligibility', 'write-command'], ['response-delivery']):
                read_latency = int('bank-eligibility' in boundaries) + int('response-delivery' in boundaries)
                write_latency = int('write-command' in boundaries)
                single = {'bank-eligibility': network('selection', 16, 16, 1),
                          'write-command': network('parallel', 32, 32, 1),
                          'response-delivery': network('reduction', 32, 32, 1)}
                selected = plan | dict(write_candidate_refill_interval=1, boundaries=boundaries, stage_count=len(boundaries),
                                       structures={b: single[b] for b in boundaries},
                                       read_schedule=dict(representative_distribution=network(), preparation_depth=0,
                                                          tag_overlap=0, completion_from_issue=False, completion_alignment=0),
                                       registered_read_admission='bank-eligibility' in boundaries and 'response-delivery' in boundaries,
                                       registered_write_completion=False, read_classification_format="none",
                                       candidate_mask_control=self.mask_control(local='bank-eligibility' in boundaries, eligibility='bank-eligibility' in boundaries),
                                       ram_response_data_groups=0,
                                       additional_read_latency=read_latency,
                                       additional_write_latency=write_latency,
                                       depth=max(read_latency, write_latency))
                (root / 'memory-pipeline.json').write_text(json.dumps(selected))
                self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': selected})
            capture_only = selected | dict(boundaries=['ram-response'], stage_count=1,
                                           structures={'ram-response': network('distribution', 4, 8, 4)},
                                           additional_read_latency=1, additional_write_latency=0,
                                           depth=1, ram_response_data_groups=4)
            (root / 'memory-pipeline.json').write_text(json.dumps(capture_only))
            self.assertEqual(pipeline_identity(root, True), {'memory_pipeline': capture_only})
            initialization_only = selected | dict(boundaries=['read-initialization'], stage_count=1,
                                                   structures={'read-initialization': network('parallel', 32, 8, 4)},
                                                   additional_read_latency=1, additional_write_latency=0, depth=1)
            (root / 'memory-pipeline.json').write_text(json.dumps(initialization_only))
            with self.assertRaises(ValueError):
                pipeline_identity(root, True)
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
                control = dict(groups=network(), scalar_instances=instances, total_scalar_instances=sum(instances),
                               boundaries=[], additional_launch_latency=0, registered_start=False)
                stages = [dict(stage=i, scalar_instances=n, nodes=[], additional_latency=0)
                          for i, n in enumerate(instances)]
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | dict(stage_control=control, result_delivery=stages)))
                self.assertEqual(pipeline_identity(root, True)['memory_pipeline']['stage_control'], control)

    def test_candidate_mask_ownership_preserves_local_geometry_and_zero_latency(self):
        plan = self.plan()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for patch in (dict(ownership='slot-prepared'), dict(local_groups=127),
                          dict(exclusion_lanes_per_group=32), dict(reused_valid_bits=0),
                          dict(additional_register_bits=1), dict(additional_latency=1),
                          dict(additional_register_bits=False)):
                (root / 'memory-pipeline.json').write_text(json.dumps(
                    plan | dict(candidate_mask_control=plan['candidate_mask_control'] | patch)))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)
            for value in (None, {}, self.mask_control(local=False)):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | dict(candidate_mask_control=value)))
                with self.assertRaises(ValueError):
                    pipeline_identity(root, True)

    def test_result_delivery_tracks_geometry_boundaries_and_latency(self):
        original = pipeline_identity
        plan = self.plan()
        node = dict(node=1, pipeline=dict(groups=network("parallel", 32, 16, 2), data_width=8, estimated_output_bits=256,
                                         boundaries=['requantize-output'], additional_latency=1))
        stage = plan['result_delivery'][0] | dict(nodes=[node], additional_latency=1)
        stages = [stage, *plan['result_delivery'][1:]]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def check(value):
                (root / 'memory-pipeline.json').write_text(json.dumps(value))
                return original(root, True)
            self.assertEqual(check(plan | dict(result_delivery=stages))['memory_pipeline']['result_delivery'], stages)
            for bad in (None, [], [stage], [stage | dict(stage=1), *stages[1:]],
                        [stage | dict(additional_latency=0), *stages[1:]],
                        [stage | dict(scalar_instances=16), *stages[1:]],
                        [stage | dict(nodes=[node, node]), *stages[1:]]):
                with self.assertRaises(ValueError):
                    check(plan | dict(result_delivery=bad))
            for patch in (dict(data_width=True), dict(data_width=0), dict(estimated_output_bits=128),
                          dict(boundaries=['unknown']), dict(additional_latency=0), dict(additional_latency=True)):
                bad_node = node | dict(pipeline=node['pipeline'] | patch)
                with self.assertRaises(ValueError):
                    check(plan | dict(result_delivery=[stage | dict(nodes=[bad_node]), *stages[1:]]))

    def test_replay_delivery_binds_complete_geometry_and_latency(self):
        plan = self.plan()
        entry = dict(scalar_instances=32, taps=288, data_width=8, snapshot_bits=2304,
                     broadcast_bits=256, selection=network('selection', 288, 16, 18, 2, 1),
                     broadcast=network('distribution', 2, 16, 2),
                     parameters=network('parallel', 32, 1, 32),
                     snapshot=network('distribution', 18, 16, 2, 18),
                     boundaries=['conv-replay'], additional_latency=3, capacity=4, registered_ready=True,
                     parameter_response_latency=1, snapshot_commit_latency=2)
        stage = dict(stage=2, pipeline=entry)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def check(stages):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | dict(replay_delivery=stages)))
                return pipeline_identity(root, True)
            self.assertEqual(check([stage])['memory_pipeline']['replay_delivery'], [stage])
            for bad in (None, [stage, stage], [stage | dict(stage=True)],
                        [stage | dict(stage=7)], [stage | dict(pipeline=None)]):
                with self.assertRaises(ValueError):
                    check(bad)
            for patch in (dict(scalar_instances=16), dict(taps=True), dict(data_width=0),
                          dict(snapshot_bits=2303), dict(broadcast_bits=True),
                          dict(boundaries=['unknown']), dict(additional_latency=0),
                          dict(additional_latency=True), dict(parameter_response_latency=True),
                          dict(parameter_response_latency=None), dict(snapshot_commit_latency=1),
                          dict(snapshot_commit_latency=-1), dict(capacity=1), dict(capacity=True), dict(registered_ready=1), dict(registered_ready=False)):
                with self.assertRaises(ValueError):
                    check([stage | dict(pipeline=entry | patch)])

    def test_paired_add_operand_geometry_and_latency_are_bound(self):
        plan = self.plan()
        entry = dict(groups=network("parallel", 32, 16, 2), scalar_instances=32, primary_width=8, skip_width=8,
                     aggregate_input_bits=512, boundaries=['paired-add-operands'], additional_latency=1)
        stage = dict(stage=0, pipeline=entry)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def check(value):
                (root / 'memory-pipeline.json').write_text(json.dumps(plan | dict(operand_delivery=value)))
                return pipeline_identity(root, True)
            self.assertEqual(check([stage])['memory_pipeline']['operand_delivery'], [stage])
            for bad in (None, [stage, stage], [stage | dict(stage=True)],
                        [stage | dict(stage=7)], [stage | dict(pipeline=None)]):
                with self.assertRaises(ValueError):
                    check(bad)
            for patch in (dict(scalar_instances=16), dict(primary_width=True), dict(skip_width=0),
                          dict(aggregate_input_bits=511), dict(boundaries=['unknown']),
                          dict(additional_latency=0), dict(additional_latency=True)):
                with self.assertRaises(ValueError):
                    check([stage | dict(pipeline=entry | patch)])

    def test_legacy_receipt_can_only_represent_disabled_pipelining(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ('image.bit', 'post_synth.dcp', 'post_route.dcp'):
                (root / name).write_bytes(b'fixture')
            (root / 'build-receipt.txt').write_text('bitstream_file=image.bit\n')
            receipt_hashes(root, expected={'PIPELINING': '0'})
            with self.assertRaisesRegex(ValueError, 'selection mismatch'):
                receipt_hashes(root, expected={'PIPELINING': '1'})
