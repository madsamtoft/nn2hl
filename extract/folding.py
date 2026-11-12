"""Value-preserving graph rewrites for constant projection layouts."""

import copy

import numpy as np
from onnx import numpy_helper

from .graph import extract_attributes, get_initializer_map, get_producer_map, resolve_initializer, get_identity_map


def fold_constant_transposes(model):
    """Move a transpose of Q/DQ(constant) before Q/DQ, remapping its axis.

    Clone the parameter path: other consumers retain their original layout.
    Activation transposes are deliberately left in the graph.
    """
    model = copy.deepcopy(model)
    producers = get_producer_map(model)
    initializers = get_initializer_map(model)
    identities = get_identity_map(model)
    rewritten = []
    for node in model.graph.node:
        dq = producers.get(node.input[0]) if node.op_type == 'Transpose' else None
        q = producers.get(dq.input[0]) if dq is not None and dq.op_type == 'DequantizeLinear' else None
        array = (resolve_initializer(q.input[0], initializers, identities)
                 if q is not None and q.op_type == 'QuantizeLinear' else None)
        if array is None:
            rewritten.append(node)
            continue
        perm = extract_attributes(node).get('perm', list(reversed(range(array.ndim))))
        name = node.output[0] + '.weight'
        model.graph.initializer.append(numpy_helper.from_array(np.transpose(array, perm).copy(), name))
        for original, output in ((q, name + '.quantized'), (dq, node.output[0])):
            clone = copy.deepcopy(original)
            clone.name = node.name + '/' + original.op_type
            clone.input[0] = name if original is q else name + '.quantized'
            clone.output[0] = output
            # ONNX defaults to axis=1 for vector quantization parameters.
            scale = resolve_initializer(original.input[1], initializers, identities)
            if scale is not None and scale.size > 1:
                old_axis = extract_attributes(original).get('axis', 1) % array.ndim
                from onnx import helper
                attributes = [a for a in clone.attribute if a.name != 'axis']
                del clone.attribute[:]
                clone.attribute.extend(attributes)
                clone.attribute.append(helper.make_attribute('axis', perm.index(old_axis)))
            rewritten.append(clone)
    del model.graph.node[:]
    model.graph.node.extend(rewritten)
    return model
