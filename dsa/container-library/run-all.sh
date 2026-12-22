#!/bin/sh
# Builds the three implementations, runs the demo and the differential test
# in each language, and checks that all three print exactly the same thing.
# Usage: sh run-all.sh [seed ...]      (default seeds: 2026 1 777)
set -eu
cd "$(dirname "$0")"
OUT=$(mktemp -d)
SEEDS=${*:-"2026 1 777"}

echo "== build"
g++ -std=c++20 -O2 -Wall -Wextra -o "$OUT/demo" cpp/demo.cpp
g++ -std=c++20 -O2 -Wall -Wextra -o "$OUT/difftest" cpp/difftest.cpp
javac -Xlint:all -Werror -d "$OUT/classes" java/lib/*.java java/*.java

run() {  # run <lang> <program args...>: one implementation
    case "$1" in
        cpp) shift; "$OUT/$@" ;;
        java) shift; P=$1; shift; java -cp "$OUT/classes" "$(echo "$P" | sed 's/demo/Demo/;s/difftest/DiffTest/')" "$@" ;;
        python) shift; P=$1; shift; python3 "python/$P.py" "$@" ;;
    esac
}

echo "== demo (data/commands.txt)"
for lang in cpp java python; do run $lang demo < data/commands.txt > "$OUT/demo-$lang.txt"; done
cmp "$OUT/demo-cpp.txt" "$OUT/demo-java.txt" && cmp "$OUT/demo-cpp.txt" "$OUT/demo-python.txt"
cat "$OUT/demo-cpp.txt"
echo "demo: 3 languages, identical output ($(wc -l < "$OUT/demo-cpp.txt") lines)"

for seed in $SEEDS; do
    echo "== differential test, seed $seed"
    for lang in cpp java python; do run $lang difftest "$seed" > "$OUT/test-$lang.txt"; done
    cmp "$OUT/test-cpp.txt" "$OUT/test-java.txt" && cmp "$OUT/test-cpp.txt" "$OUT/test-python.txt"
    cat "$OUT/test-cpp.txt"
done

echo "== the test must catch a planted bug (heap sift-down ignores the right child)"
for lang in cpp java python; do
    if run $lang difftest 2026 --break-heap > "$OUT/broken-$lang.txt"; then
        echo "$lang: the planted bug was NOT caught"; exit 1
    fi
done
cmp "$OUT/broken-cpp.txt" "$OUT/broken-java.txt" && cmp "$OUT/broken-cpp.txt" "$OUT/broken-python.txt"
grep -A1 BinaryHeap "$OUT/broken-cpp.txt"
echo "ALL CHECKS PASSED"
