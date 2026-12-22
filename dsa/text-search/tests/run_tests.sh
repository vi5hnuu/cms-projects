#!/bin/sh
# Builds the engines, checks every language against data/expected.txt, then runs the stress test.
# Stops at the first failure; ends with 'ALL CHECKS PASSED' only when everything passed.
set -eu
cd "$(dirname "$0")/.."
sh run.sh build
mkdir -p build/out
for lang in cpp java python; do
    sh run.sh "$lang" data/docs.txt < data/queries.txt > "build/out/sample-$lang.txt"
    if diff -u data/expected.txt "build/out/sample-$lang.txt"; then
        echo "sample: $lang output matches data/expected.txt"
    else
        echo "sample: $lang output DIFFERS from data/expected.txt"; exit 1
    fi
done
python3 tests/brute.py data/docs.txt < data/queries.txt > build/out/sample-brute.txt
if diff -u data/expected.txt build/out/sample-brute.txt; then
    echo "sample: brute-force scan agrees with data/expected.txt"
else
    echo "sample: brute-force scan DIFFERS from data/expected.txt"; exit 1
fi
python3 tests/stress.py "${STRESS_SEEDS:-150}"
echo "ALL CHECKS PASSED"
