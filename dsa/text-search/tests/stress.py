"""Seeded differential stress test.

For each seed: generate a small corpus (near-duplicates, empty documents, mixed case and
punctuation) and a script of commands, run the C++, Java and Python engines and the
brute-force scan (tests/brute.py), and require all four outputs to be identical.

    python3 tests/stress.py [SEEDS]          (run from the project folder, after `sh run.sh build`)
"""
import os
import random
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VOCAB = ["bread", "bead", "bed", "beds", "oven", "over", "open", "warm", "water", "wax", "tomato",
         "tomatoes", "shed", "she", "a", "the", "kitchen", "kitten", "3", "2b", "rye", "rake"]
WEIGHTS = [8, 2, 3, 2, 7, 2, 2, 5, 5, 1, 4, 2, 3, 2, 9, 12, 3, 1, 1, 1, 2, 2]


def decorate(rng, word):
    if rng.random() < 0.15:
        word = word.upper()
    elif rng.random() < 0.15:
        word = word.capitalize()
    return word + rng.choice(["", "", "", "", ",", ".", "!", ";", " -", "'s"])


def make_doc(rng, earlier):
    if earlier and rng.random() < 0.3:                 # a near-copy of an earlier document
        words = list(rng.choice(earlier))
        for _ in range(rng.randint(0, 2)):
            if words and rng.random() < 0.5:
                words[rng.randrange(len(words))] = rng.choices(VOCAB, WEIGHTS)[0]
            else:
                words.insert(rng.randint(0, len(words)), rng.choices(VOCAB, WEIGHTS)[0])
    else:
        words = rng.choices(VOCAB, WEIGHTS, k=rng.choice([0, 1, 2, 4, 6, 8, 10, 12, 14]))
    earlier.append(words)
    text = " ".join(decorate(rng, w) for w in words)
    return text if text and not text.startswith("#") else "..."


def mutate(rng, word):
    w = list(word)
    for _ in range(rng.randint(0, 2)):
        r = rng.random()
        if r < 0.33 and w:
            del w[rng.randrange(len(w))]
        elif r < 0.66:
            w.insert(rng.randint(0, len(w)), rng.choice("abdeortw"))
        elif w:
            w[rng.randrange(len(w))] = rng.choice("abdeortw")
    return "".join(w) or "x"


def make_commands(rng, earlier):
    words = lambda lo, hi: " ".join(rng.choices(VOCAB + ["zzz"], WEIGHTS + [1], k=rng.randint(lo, hi)))
    cmds = []
    for _ in range(rng.randint(15, 40)):
        kind = rng.choice(["and", "and", "or", "phrase", "phrase", "prefix", "top", "top", "fuzzy", "dupes",
                           "add", "stats"])
        if kind in ("and", "or"):
            cmds.append(f"{kind} {words(1, 3)}")
        elif kind == "phrase":
            doc = rng.choice(earlier) if earlier else []
            if doc and rng.random() < 0.7:
                s = rng.randrange(len(doc))
                cmds.append("phrase " + " ".join(doc[s:s + rng.randint(1, 3)]))
            else:
                cmds.append(f"phrase {words(1, 3)}")
        elif kind == "prefix":
            p = rng.choice(VOCAB)[:rng.randint(0, 3)] or "!"
            cmds.append(f"prefix {p} {rng.randint(1, 5)}")
        elif kind == "top":
            cmds.append(f"top {rng.randint(1, 4)} {words(1, 4)}")
        elif kind == "fuzzy":
            cmds.append(f"fuzzy {mutate(rng, rng.choice(VOCAB))}")
        elif kind == "dupes":
            cmds.append(f"dupes {rng.randint(1, 4)} {rng.choice(['1/3', '1/2', '2/3', '3/4', '1/1'])}")
        elif kind == "add":
            cmds.append("add " + make_doc(rng, earlier))
        else:
            cmds.append("stats")
    return "\n".join(cmds) + "\n"


def run(cmd, docs, script):
    r = subprocess.run(cmd + [docs], input=script, capture_output=True, text=True, cwd=ROOT)
    if r.returncode != 0:
        raise SystemExit(f"{' '.join(cmd)} failed:\n{r.stderr}")
    return r.stdout


def main():
    seeds = int(sys.argv[1]) if len(sys.argv) > 1 else 150
    engines = {
        "cpp": ["sh", "run.sh", "cpp"],
        "java": ["sh", "run.sh", "java"],
        "python": ["sh", "run.sh", "python"],
        "brute": ["python3", "tests/brute.py"],
    }
    commands = 0
    with tempfile.TemporaryDirectory() as tmp:
        for seed in range(1, seeds + 1):
            rng = random.Random(seed)
            earlier = []
            docs = [make_doc(rng, earlier) for _ in range(rng.randint(1, 14))]
            path = os.path.join(tmp, "docs.txt")
            with open(path, "w", encoding="utf-8") as f:
                f.write("\n".join(docs) + "\n")
            script = make_commands(rng, earlier)
            outs = {name: run(cmd, path, script) for name, cmd in engines.items()}
            if len(set(outs.values())) != 1:
                print(f"seed {seed}: outputs differ")
                print("documents:\n" + "\n".join(docs))
                print("commands:\n" + script)
                for name, o in outs.items():
                    print(f"--- {name}\n{o}")
                sys.exit(1)
            commands += script.count("\n")
    print(f"stress: {seeds} seeds, {commands} commands: cpp, java, python and brute agree")


main()
