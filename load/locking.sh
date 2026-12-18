#!/usr/bin/env bash
# pessimistic vs optimistic locking, same workloads, same machine.
#   ./load/locking.sh                 (SKIP_BUILD=1 to reuse the image)
# results go to load/results/locking-<mode>-<workload>-r<n>.json
set -euo pipefail
cd "$(dirname "$0")/.."
RATE=${RATE:-300}
DURATION=${DURATION:-30s}
REPEAT=${REPEAT:-3}

for locking in pessimistic optimistic; do
  export LEDGER_LOCKING=$locking
  docker compose up -d ${SKIP_BUILD:+--no-build} --force-recreate ledger > /dev/null 2>&1
  until curl -sf localhost:8080/actuator/health > /dev/null; do sleep 1; done
  # a fresh jvm is slow for its first few thousand requests, don't measure that
  RATE=$RATE DURATION=20s MODES=spread OUT=warmup SKIP_BUILD=1 ./load/run.sh > /dev/null
  for workload in spread hot; do
    for r in $(seq 1 "$REPEAT"); do
      RATE=$RATE DURATION=$DURATION MODES=$workload OUT=locking-$locking-$workload-r$r SKIP_BUILD=1 ./load/run.sh > /dev/null
    done
    retries=$(curl -s localhost:8080/actuator/prometheus | awk '/^ledger_optimistic_retries_total/{print int($2)}')
    echo "$locking $workload done, optimistic retries so far: ${retries:-0}"
  done
done
rm -f load/results/warmup.json
