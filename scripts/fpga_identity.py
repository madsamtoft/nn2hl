"""Bind emitted Mini RTL to the model, parameters and elaboration settings."""
import argparse
import json
from pathlib import Path

from verification.reference.provenance import read_json, sha256


def model_identity(model, artifacts=Path('artifacts')):
    metadata = artifacts / model / 'model.json'
    data = read_json(metadata)
    return {'model_sha256': sha256(metadata),
            'parameter_sha256': {p['file']: sha256(artifacts / model / p['file'])
                                 for p in data['parameters'].values()}}


def rtl_hashes(directory):
    return {p.relative_to(directory).as_posix(): sha256(p)
            for p in sorted(directory.rglob('*')) if p.suffix in ('.v', '.sv', '.vhd', '.vhdl')}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--model', required=True)
    parser.add_argument('--parallelism', required=True, type=int)
    parser.add_argument('--rtl-dir', required=True, type=Path)
    parser.add_argument('--baud', required=True, type=int)
    parser.add_argument('--requantize', required=True, type=int)
    parser.add_argument('--softmax', required=True, type=int)
    args = parser.parse_args()
    identity = dict(model_identity(args.model), model=args.model, parallelism=args.parallelism,
                    top='ShengtengMiniTop', profile='shengteng_mini', clock_input_mhz=50,
                    clock_output_mhz=100, primitive='PLL', baud=args.baud,
                    precision={'requantize_fractional_bits': args.requantize,
                               'softmax_fractional_bits': args.softmax},
                    rtl_sha256=rtl_hashes(args.rtl_dir))
    if 'ShengtengMiniTop.sv' not in identity['rtl_sha256']:
        raise ValueError('Missing Mini RTL')
    (args.rtl_dir / 'identity.json').write_text(json.dumps(identity, indent=2) + '\n')


if __name__ == '__main__':
    main()
