"""writes dashboards/ledger.json. edit this, not the json.

    python3 deploy/grafana/gen.py
"""
import json, os

DS = {"type": "prometheus", "uid": "prom"}
panels = []
cursor = {"x": 0, "y": 0, "h": 0}


def panel(title, kind, targets, w, h, unit="short", desc="", defaults=None, **extra):
    if cursor["x"] + w > 24:
        cursor["x"], cursor["y"], cursor["h"] = 0, cursor["y"] + cursor["h"], 0
    p = {
        "id": len(panels) + 1, "title": title, "type": kind, "datasource": DS, "description": desc,
        "gridPos": {"x": cursor["x"], "y": cursor["y"], "w": w, "h": h},
        "targets": [{"datasource": DS, "refId": chr(65 + i), "expr": e, "legendFormat": l}
                    for i, (e, l) in enumerate(targets)],
        "fieldConfig": {"defaults": {"unit": unit, **(defaults or {})}, "overrides": []},
        "options": {"legend": {"displayMode": "list", "placement": "bottom"}, "tooltip": {"mode": "multi"}},
    }
    p.update(extra)
    panels.append(p)
    cursor["x"] += w
    cursor["h"] = max(cursor["h"], h)


def thresholds(*steps):
    return {"thresholds": {"mode": "absolute", "steps": [{"color": c, "value": v} for v, c in steps]}}


stat = {"colorMode": "background", "graphMode": "none", "reduceOptions": {"calcs": ["lastNotNull"]}}

# top row: is the ledger correct, is it up, is it keeping up
panel("Books balance", "stat", [("ledger_reconciliation_problems", "")], 6, 4,
      desc="Problems found by the last reconciliation. Anything but 0 is an incident.",
      defaults={**thresholds((None, "green"), (1, "red")),
                "mappings": [{"type": "value", "options": {"0": {"text": "YES"}}}]},
      options=stat)
panel("Transfers / s", "stat", [('sum(rate(ledger_transfers_total{outcome="ok"}[1m]))', "")], 6, 4, unit="ops",
      defaults={"color": {"mode": "fixed", "fixedColor": "blue"}},
      options={**stat, "colorMode": "value", "graphMode": "area"})
panel("Outbox lag", "stat", [("ledger_outbox_oldest_unpublished_seconds", "")], 6, 4, unit="s",
      desc="Age of the oldest event not yet on kafka.",
      defaults=thresholds((None, "green"), (10, "orange"), (60, "red")), options=stat)
panel("Pending holds", "stat", [("ledger_holds_pending", "")], 6, 4,
      defaults={"color": {"mode": "fixed", "fixedColor": "purple"}}, options={**stat, "colorMode": "value"})

panel("Transfers by outcome", "timeseries", [("sum by (outcome) (rate(ledger_transfers_total[1m]))", "{{outcome}}")],
      12, 8, unit="ops", desc="ok vs refused. A jump in insufficient_funds is usually a client bug, not the ledger.")
panel("Money moved / min", "timeseries",
      [("sum by (currency) (increase(ledger_money_moved_minor_units_total[1m])) / 100", "{{currency}}")],
      12, 8, desc="Committed transfer volume, in major units (dollars, euros).")

panel("Request latency", "timeseries", [
    ('histogram_quantile(0.5, sum by (le, uri, method) (rate(http_server_requests_seconds_bucket{uri=~"/transfers|/holds.*"}[1m])))', "p50 {{method}} {{uri}}"),
    ('histogram_quantile(0.99, sum by (le, uri, method) (rate(http_server_requests_seconds_bucket{uri=~"/transfers|/holds.*"}[1m])))', "p99 {{method}} {{uri}}"),
], 12, 8, unit="s")
panel("Responses by status", "timeseries",
      [('sum by (status) (rate(http_server_requests_seconds_count{uri!~"/actuator.*"}[1m]))', "{{status}}")],
      12, 8, unit="reqps", desc="422 is a refused transfer and normal. 5xx is not.")

panel("Outbox backlog", "timeseries", [("ledger_outbox_unpublished", "unpublished events")], 12, 7,
      desc="Grows while kafka is unreachable, drains when it's back.")
panel("Idempotent replays / s", "timeseries", [("rate(ledger_idempotent_replays_total[1m])", "replays")], 12, 7,
      unit="ops", desc="Clients retrying. A spike usually means timeouts somewhere between them and us.")

dash = {"uid": "ledger", "title": "payments-ledger", "tags": ["ledger"], "timezone": "browser",
        "schemaVersion": 39, "refresh": "5s", "time": {"from": "now-15m", "to": "now"}, "panels": panels}
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "dashboards", "ledger.json")
json.dump(dash, open(out, "w"), indent=2)
print("wrote", out)
