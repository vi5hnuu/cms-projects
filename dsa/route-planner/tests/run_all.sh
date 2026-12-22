#!/bin/sh
# Runs every check of the project. Inside the Docker image: docker run --rm route-planner
# Ends with 'ALL CHECKS PASSED' only when every golden file matches in every language and the stress test passes.
set -e
cd "$(dirname "$0")/.."
status=0
for map in town city; do
  for lang in cpp java python; do
    case $lang in
      cpp) cmd="cpp/planner" ;;
      java) cmd="java -cp java/out Planner" ;;
      python) cmd="python3 python/planner.py" ;;
    esac
    $cmd data/$map.map data/$map.cmd > /tmp/$map-$lang.out
    # 'time:' lines are wall-clock measurements; everything else must match the expected file exactly
    if grep -v '^time:' /tmp/$map-$lang.out | cmp -s - tests/expected/$map.out; then
      echo "golden $map: $lang OK  $(grep '^time:' /tmp/$map-$lang.out || true)"
    else
      echo "golden $map: $lang DIFFERS"; status=1
    fi
  done
done
python3 tests/stress.py "${STRESS_CASES:-60}" "${STRESS_SEED:-2026}" || status=1
if [ $status -eq 0 ]; then
  echo "ALL CHECKS PASSED"
else
  echo "SOME CHECKS FAILED"
fi
exit $status
