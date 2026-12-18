#!/usr/bin/env bash
# starts the stack, runs k6 against it, keeps the summary.
#   ./load/run.sh                         spread + hot, 300 req/s for 60s each
#   RATE=600 DURATION=30s ./load/run.sh
#   SKIP_BUILD=1 ./load/run.sh            reuse the image you already have
set -euo pipefail
cd "$(dirname "$0")/.."

RATE=${RATE:-300}
DURATION=${DURATION:-60s}
MODES=${MODES:-"spread hot"}
SHARDS=${SHARDS:-0}   # balance shards for the merchant in hot mode
mkdir -p load/results

if [ -z "${SKIP_BUILD:-}" ]; then build=--build; else build=--no-build; fi
docker compose up -d $build
until curl -sf localhost:8080/actuator/health > /dev/null; do sleep 1; done
ADMIN=${LEDGER_ADMIN_TOKEN:-dev-admin-token}
# a fresh tenant for this run, its api key goes to k6
KEY=$(curl -s -XPOST localhost:8080/admin/tenants -H "Authorization: Bearer $ADMIN" \
  -H 'content-type: application/json' -d '{"name":"load test"}' | python3 -c "import json,sys; print(json.load(sys.stdin)['apiKey'])")

for mode in $MODES; do
  echo "--- $mode, $RATE req/s for $DURATION"
  docker run --rm --network host -u "$(id -u):$(id -g)" -v "$PWD/load:/load" grafana/k6:0.55.0 run --quiet \
    -e BASE=http://localhost:8080 -e KEY="$KEY" -e MODE="$mode" -e SHARDS="$SHARDS" -e RATE="$RATE" -e DURATION="$DURATION" \
    --summary-export "/load/results/${OUT:-$mode}.json" /load/transfers.js | tail -25
done

echo "--- reconciliation after the load"
curl -s -XPOST localhost:8080/admin/reconciliation -H "Authorization: Bearer $ADMIN" | python3 -c "
import json, sys
r = json.load(sys.stdin)
print('clean' if not (r['balanceMismatches'] or r['heldMismatches'] or r['unbalancedTransfers'] or r['transfersWithWrongEntryCount'] or r['refundTotalsWrong'] or any(t['total'] for t in r['currencyTotals'])) else 'NOT CLEAN', '-', r['transfers'], 'transfers,', r['entries'], 'entries')"
