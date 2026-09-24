"""Executable algorithm checks, not a substitute for Chisel/RTL simulation."""
import random
from collections import deque


def gather(tensor, lanes, addresses, mask):
    # Simulate one read per stripe per cycle, broadcasting duplicate addresses.
    pending = {i for i, valid in enumerate(mask) if valid}
    result = [0] * len(addresses)
    cycles = 0
    while pending:
        grants = []
        for stripe in range(min(lanes, len(tensor))):
            candidates = sorted(i for i in pending if addresses[i] % lanes == stripe)
            if candidates:
                address = addresses[candidates[0]]
                grants.extend(i for i in candidates if addresses[i] == address)
        assert grants
        for i in grants:
            result[i] = tensor[addresses[i]]
            pending.remove(i)
        cycles += 1
    return result, max(1, cycles)


def check_gather(rng):
    count = 0
    for n in (1, 2, 7, 16, 31):
        for lanes in (1, 2, 3, 8):
            for ports in (1, 2, 8):
                for _ in range(100):
                    tensor = [rng.randrange(-128, 128) for _ in range(n)]
                    addresses = [rng.randrange(n) for _ in range(ports)]
                    mask = [rng.choice((False, True)) for _ in range(ports)]
                    actual, cycles = gather(tensor, lanes, addresses, mask)
                    assert actual == [tensor[a] if m else 0 for a, m in zip(addresses, mask)]
                    # Unique addresses sharing a stripe determine the exact latency.
                    expected = max([1] + [len({a for a, m in zip(addresses, mask)
                                               if m and a % lanes == s}) for s in range(lanes)])
                    assert cycles == expected
                    count += 1
    return count


def check_ownership(rng):
    count = 0
    for n in (1, 7, 16):
        for lanes in (1, 2, 3, 8):
            full = [False, False]
            banks = [[], []]
            read_bank = write_bank = 0
            write_index = 0
            expected = deque()
            source = [rng.randrange(-128, 128) for _ in range(n)]
            for cycle in range(4000):
                if cycle % 317 == 0:
                    full = [False, False]
                    banks = [[], []]
                    read_bank = write_bank = write_index = 0
                    expected.clear()
                # Evaluate both handshakes from the pre-clock state.
                write = not full[write_bank] and rng.random() < .8
                release = full[read_bank] and rng.random() < .15
                if full[read_bank]:
                    assert banks[read_bank] == expected[0]
                if write and full[read_bank]:
                    assert write_bank != read_bank
                if release:
                    assert banks[read_bank] == expected.popleft()
                    full[read_bank] = False
                    read_bank ^= 1
                if write:
                    if write_index == 0:
                        banks[write_bank] = []
                    banks[write_bank].extend(source[write_index:write_index + lanes])
                    if write_index + lanes >= n:
                        full[write_bank] = True
                        expected.append(source[:])
                        source = [rng.randrange(-128, 128) for _ in range(n)]
                        write_bank ^= 1
                        write_index = 0
                    else:
                        write_index += lanes
                assert len(expected) == sum(full)
                assert 0 <= len(expected) <= 2
                count += 1
    return count


def check_convolution(rng):
    count = 0
    # Independently compare gathered MAC operands to direct convolution indexing.
    for lanes in (1, 2, 3, 8):
        for width, height, kernel, stride, padding in ((5, 1, 1, 2, 0), (5, 4, 3, 1, 1), (4, 3, 2, 2, 0)):
            ic, oc = 2, 3
            x = [rng.randrange(-8, 8) for _ in range(ic * height * width)]
            w = [rng.randrange(-8, 8) for _ in range(oc * ic * kernel * kernel)]
            oh = (height + 2 * padding - kernel) // stride + 1
            ow = (width + 2 * padding - kernel) // stride + 1
            total = oc * oh * ow
            direct = []
            for o in range(oc):
                for y in range(oh):
                    for xx in range(ow):
                        acc = 0
                        for c in range(ic):
                            for ky in range(kernel):
                                for kx in range(kernel):
                                    iy, ix = y * stride + ky - padding, xx * stride + kx - padding
                                    if 0 <= iy < height and 0 <= ix < width:
                                        acc += x[(c * height + iy) * width + ix] * w[((o * ic + c) * kernel + ky) * kernel + kx]
                        direct.append(acc)
            actual = []
            for start in range(0, total, lanes):
                accum = [0] * lanes
                for c in range(ic):
                    for ky in range(kernel):
                        for kx in range(kernel):
                            addresses, masks, weights = [], [], []
                            for lane in range(lanes):
                                index = start + lane
                                safe = index if index < total else 0
                                o, pos = divmod(safe, oh * ow)
                                y, xx = divmod(pos, ow)
                                iy, ix = y * stride + ky - padding, xx * stride + kx - padding
                                inside = index < total and 0 <= iy < height and 0 <= ix < width
                                addresses.append((c * height + iy) * width + ix if inside else c * height * width)
                                masks.append(inside)
                                weights.append(w[((o * ic + c) * kernel + ky) * kernel + kx])
                            values, _ = gather(x, lanes, addresses, masks)
                            accum = [a + v * weight for a, v, weight in zip(accum, values, weights)]
                actual.extend(accum[:min(lanes, total - start)])
            assert actual == direct
            count += 1
    return count


if __name__ == '__main__':
    rng = random.Random(20260924)
    print(f'PASS: {check_gather(rng)} randomized gather cases')
    print(f'PASS: {check_ownership(rng)} bank ownership cycles with stalls and resets')
    print(f'PASS: {check_convolution(rng)} convolution configurations vs direct reference')
    print('RTL compilation/simulation was not performed by these algorithm checks.')
