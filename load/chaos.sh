#!/usr/bin/env bash
# load + real failures, then proof nothing was lost.
#
# while k6 sends transfers: kill -9 the ledger, kill -9 postgres, stop kafka,
# kill -9 the activity service.
# requests fail while things are down, that's expected. what's not allowed:
#   - a transfer the client got a 201 for that isn't in the database
#   - one that's in the database but never made it to kafka
#   - books that don't reconcile
#   - the activity service ending up with a different balance than the ledger
#
#   ./load/chaos.sh                 (SKIP_BUILD=1 to reuse the image)
set -uo pipefail
cd "$(dirname "$0")/.."
P=${COMPOSE_PROJECT_NAME:-$(basename "$PWD")}

if [ -z "${SKIP_BUILD:-}" ]; then build=--build; else build=--no-build; fi
docker compose up -d $build
until curl -sf localhost:8080/actuator/health > /dev/null; do sleep 1; done
ADMIN=${LEDGER_ADMIN_TOKEN:-dev-admin-token}
# a fresh tenant for this run, its api key goes to k6
KEY=$(curl -s -XPOST localhost:8080/admin/tenants -H "Authorization: Bearer $ADMIN" \
  -H 'content-type: application/json' -d '{"name":"load test"}' | python3 -c "import json,sys; print(json.load(sys.stdin)['apiKey'])")

log=$(mktemp)
echo "k6: 200 transfers/s for 75s"
docker run --rm --network host -u "$(id -u):$(id -g)" -v "$PWD/load:/load" grafana/k6:0.55.0 run --quiet \
  -e BASE=http://localhost:8080 -e KEY="$KEY" -e RATE=200 -e DURATION=75s -e LOG_ACKS=1 /load/transfers.js > "$log" 2>&1 &
k6=$!

event() { echo "$(date +%T)  $*"; }
sleep 15; event "kill -9 ledger";   docker kill -s KILL "$P-ledger-1" > /dev/null
sleep 5;  event "start ledger";     docker start "$P-ledger-1" > /dev/null
sleep 15; event "kill -9 postgres"; docker kill -s KILL "$P-postgres-1" > /dev/null
sleep 5;  event "start postgres";   docker start "$P-postgres-1" > /dev/null
sleep 10; event "stop kafka";       docker stop "$P-kafka-1" > /dev/null
sleep 10; event "start kafka";      docker start "$P-kafka-1" > /dev/null
sleep 5;  event "kill -9 activity"; docker kill -s KILL "$P-activity-1" > /dev/null
sleep 3;  event "start activity";   docker start "$P-activity-1" > /dev/null
wait $k6
event "k6 done"
until curl -sf localhost:8080/actuator/health > /dev/null; do sleep 1; done

grep -o 'ACK [0-9a-f-]*' "$log" | cut -d' ' -f2 | sort -u > /tmp/acked.txt
echo "acknowledged transfers: $(wc -l < /tmp/acked.txt)"

# 1. every 201 is in the database
python3 - "$P" <<'PY'
import subprocess, sys
ids = open('/tmp/acked.txt').read().split()
missing = 0
for i in range(0, len(ids), 2000):
    chunk = ids[i:i + 2000]
    sql = "select count(*) from transfers where id in (" + ",".join(f"'{x}'" for x in chunk) + ")"
    out = subprocess.run(["docker", "exec", f"{sys.argv[1]}-postgres-1", "psql", "-U", "ledger", "-tAc", sql],
                         capture_output=True, text=True).stdout.strip()
    missing += len(chunk) - int(out)
print(f"acknowledged but missing from the database: {missing}")
sys.exit(1 if missing else 0)
PY
db_ok=$?

# 2. the outbox drains once kafka is back, and every acked transfer is on the topic
for i in $(seq 1 60); do
  left=$(curl -s localhost:8080/actuator/prometheus | awk '/^ledger_outbox_unpublished /{print int($2)}')
  [ "$left" = "0" ] && break; sleep 1
done
echo "outbox events still waiting: $left"
docker exec "$P-kafka-1" /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic ledger.transfers --from-beginning --timeout-ms 15000 --property print.key=true 2>/dev/null \
  | cut -f1 | sort -u > /tmp/on_kafka.txt
missing_kafka=$(comm -23 /tmp/acked.txt /tmp/on_kafka.txt | wc -l)
echo "acknowledged but never published: $missing_kafka"

# 3. the books
clean=$(curl -s -XPOST localhost:8080/admin/reconciliation -H "Authorization: Bearer $ADMIN" | python3 -c "
import json, sys
r = json.load(sys.stdin)
ok = not (r['balanceMismatches'] or r['heldMismatches'] or r['unbalancedTransfers'] or r['transfersWithWrongEntryCount'] or r['refundTotalsWrong'] or any(t['total'] for t in r['currencyTotals']))
print('clean' if ok else 'NOT CLEAN', '-', r['transfers'], 'transfers')")
echo "reconciliation: $clean"

# 4. the downstream copy agrees with the ledger, account by account
sleep 10  # let the activity service finish the backlog
python3 - "$P" <<'PY'
import subprocess, sys, time
def balances(db, sql):
    out = subprocess.run(["docker", "exec", f"{sys.argv[1]}-postgres-1", "psql", "-U", "ledger", "-d", db, "-tAc", sql],
                         capture_output=True, text=True).stdout.split()
    return {line.split("|")[0]: int(line.split("|")[1]) for line in out}
for attempt in range(30):
    ledger = {k: v for k, v in balances("ledger", "select id, balance from account_balances").items() if v != 0}
    activity = {k: v for k, v in balances("activity", "select account_id, balance from account_totals").items() if v != 0}
    if ledger == activity:
        break
    time.sleep(2)
diff = sum(1 for k in set(ledger) | set(activity) if ledger.get(k) != activity.get(k))
print(f"accounts where the activity service disagrees with the ledger: {diff} of {len(ledger)}")
sys.exit(1 if diff else 0)
PY
activity_ok=$?

grep -E "http_reqs|http_req_failed" "$log" | sed 's/^ */k6 /'
[ $db_ok -eq 0 ] && [ "$missing_kafka" = "0" ] && [ "$left" = "0" ] && [[ "$clean" == clean* ]] && [ $activity_ok -eq 0 ]
