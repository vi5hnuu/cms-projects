"""Seeded generator for a grid-like town with two highways and a small island village.

usage: python3 gen_map.py ROWS COLS SEED > file.map

The random numbers come from a 64-bit linear congruential generator, so the
article's programs (C++, Java, Python) can rebuild exactly the same map.

Map format:
    n m
    x y                          n lines, town 1 first (metres)
    u v length speed clearance   m lines (metres, km/h, centimetres)
"""
import sys

MASK = (1 << 64) - 1


class Lcg:
    def __init__(self, seed):
        self.s = seed & MASK

    def next(self, k):
        """A number in 0 .. k-1."""
        self.s = (self.s * 6364136223846793005 + 1442695040888963407) & MASK
        return (self.s >> 33) % k


def ceil_dist(ax, ay, bx, by):
    d = (ax - bx) ** 2 + (ay - by) ** 2
    r = int(d ** 0.5)
    while r * r > d:
        r -= 1
    while r * r < d:
        r += 1
    return r


def generate(rows, cols, seed):
    rnd = Lcg(seed)
    xs, ys = [], []
    for r in range(rows):
        for c in range(cols):
            xs.append(c * 400 + rnd.next(121) - 60)
            ys.append(r * 400 + rnd.next(121) - 60)
    hr, hc = rows // 2, cols // 2            # the highway row and column
    roads = []
    for r in range(rows):
        for c in range(cols):
            a = r * cols + c
            for dr, dc in ((0, 1), (1, 0)):
                if r + dr >= rows or c + dc >= cols:
                    continue
                b = (r + dr) * cols + c + dc
                base = ceil_dist(xs[a], ys[a], xs[b], ys[b])
                highway = (dr == 0 and r == hr) or (dc == 0 and c == hc)
                if highway:
                    roads.append((a + 1, b + 1, base + rnd.next(11), 100, 480))
                    continue
                if rnd.next(100) < 12:       # a street that does not exist
                    continue
                speed = 50 if rnd.next(100) < 70 else 30
                length = base + rnd.next(41)
                clearance = 330 + 10 * rnd.next(13)
                roads.append((a + 1, b + 1, length, speed, clearance))
    # an island village east of the town, not linked to it yet
    n = rows * cols
    xs += [cols * 400 + 300, cols * 400 + 300]
    ys += [0, 400]
    roads.append((n + 1, n + 2, 400 + rnd.next(41), 30, 400))
    return xs, ys, roads


def main():
    rows, cols, seed = map(int, sys.argv[1:4])
    xs, ys, roads = generate(rows, cols, seed)
    out = [f"{len(xs)} {len(roads)}"]
    out += [f"{x} {y}" for x, y in zip(xs, ys)]
    out += [" ".join(map(str, road)) for road in roads]
    sys.stdout.write("\n".join(out) + "\n")


if __name__ == "__main__":
    main()
