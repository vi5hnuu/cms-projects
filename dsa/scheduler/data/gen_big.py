"""A seeded big scenario for timing: python3 data/gen_big.py SEED > data/big.txt

20,000 tasks in 200 layers with 60,000 rules, 40 workers, 50 rooms, 400 workshops by 200 tutors (two each),
60 not-both rules, 10 pins, 20,000 gigs with 15 crews per day, and 20,000 calendar lines.
"""
import random
import sys

rnd = random.Random(int(sys.argv[1]))
out = ["workers 40"]
n, layers = 20000, 200
layer = sorted(rnd.randrange(layers) for _ in range(n))
out += [f"task {v} {rnd.randint(1, 9)} t{v}" for v in range(1, n + 1)]
by_layer = [[] for _ in range(layers)]
for v in range(1, n + 1):
    by_layer[layer[v - 1]].append(v)
deps = set()
while len(deps) < 60000:
    b = rnd.randint(1, n)
    if layer[b - 1] == 0:
        continue
    lo = max(0, layer[b - 1] - 3)
    a = rnd.choice(by_layer[rnd.randrange(lo, layer[b - 1])] or [0])
    if a:
        deps.add((a, b))
out += [f"dep {a} {b}" for a, b in sorted(deps, key=lambda _: rnd.random())]
out += [f"room {r} {rnd.randint(8, 60)}" for r in range(1, 51)]
for i in range(1, 401):
    s = rnd.randint(16, 40) * 30
    out.append(f"workshop {i} {(i + 1) // 2} {rnd.randint(5, 50)} {s} {s + rnd.randint(1, 6) * 30}")
for _ in range(60):
    out.append(f"notboth {rnd.randint(1, 400)} {rnd.randint(1, 2)} {rnd.randint(1, 400)} {rnd.randint(1, 2)}")
out.append("crews 15")
out += [f"pin {rnd.randint(1, 400)} {rnd.randint(1, 2)}" for _ in range(10)]
out += [f"gig {i} {rnd.randint(1, 900)} {rnd.randint(1, 1000) * 10}" for i in range(1, 20001)]
books = 0
for _ in range(20000):
    r = rnd.random()
    if r < 0.5 or books == 0:
        s = rnd.randint(0, 10 ** 6)
        out.append(f"book {s} {s + rnd.randint(1, 120)}")
        books += 1
    elif r < 0.7:
        out.append(f"cancel {rnd.randint(1, books)}")
    elif r < 0.95:
        out.append(f"free {rnd.randint(0, 10 ** 6)} {rnd.randint(1, 300)}")
    else:
        out.append("blocks")
sys.stdout.write("\n".join(out) + "\n")
