#!/usr/bin/env python3
"""Write a synthetic pcap that opens RATE new UDP flows per second for SECONDS seconds.

usage: make_load.py RATE SECONDS out.pcap [seed=1]

Each flow has 12 packets, 2 ms apart, with random sizes. It loads the controller; the predicted
classes have no meaning.
"""
import random
import struct
import sys


def main():
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    rate, seconds = int(sys.argv[1]), int(sys.argv[2])
    rnd = random.Random(int(sys.argv[4]) if len(sys.argv) == 5 else 1)
    packets = []
    for i in range(rate * seconds):
        start = i / rate
        a, b = 0x0A000000 + 1 + i // 50000, 0xC0A80001
        for k in range(12):
            size = rnd.randint(1, 1400)
            fwd = k == 0 or rnd.random() < 0.5
            ends = (a, b, 10000 + i % 50000, 443) if fwd else (b, a, 443, 10000 + i % 50000)
            packets.append((round((start + k * 0.002) * 1e6), i, k, size, ends))
    packets.sort()
    with open(sys.argv[3], "wb") as f:
        f.write(struct.pack("<IHHiIII", 0xA1B2C3D4, 2, 4, 0, 0, 65535, 1))
        for t, _, _, size, (src, dst, sp, dp) in packets:
            data = (b"\x02" + bytes(4) + b"\x02\x02" + bytes(4) + b"\x01\x08\x00"
                    + struct.pack(">BBHHHBBHII", 0x45, 0, 28 + size, 0, 0, 64, 17, 0, src, dst)
                    + struct.pack(">HHHH", sp, dp, 8 + size, 0))
            f.write(struct.pack("<IIII", t // 1000000, t % 1000000, len(data), 14 + 28 + size) + data)


if __name__ == "__main__":
    main()
