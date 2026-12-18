"""charts from load/results. python3 load/plot.py"""
import glob, json, os
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

HERE = os.path.dirname(os.path.abspath(__file__))
TEXT, MUTED, GRID = "#1f2328", "#6b7280", "#e5e7eb"
GRAY, BLUE = "#9ca3af", "#257de0"


def median_run(rate, shards):
    runs = []
    for f in glob.glob(os.path.join(HERE, "results", f"hot-{rate}-s{shards}-r*.json")):
        d = json.load(open(f))["metrics"]["http_req_duration"]
        runs.append((d["p(99)"], d["p(50)"]))
    runs.sort()
    return runs[len(runs) // 2] if runs else None


rates = [300, 450]
fig, axes = plt.subplots(1, 2, figsize=(10, 4.2), dpi=160)
for ax, (title, idx) in zip(axes, [("p50 latency", 1), ("p99 latency", 0)]):
    w = 0.36
    for i, (shards, color, label) in enumerate([(0, GRAY, "one balance row"), (16, BLUE, "16 balance shards")]):
        ys = [median_run(r, shards)[idx] for r in rates]
        xs = [j + (i - 0.5) * (w + 0.02) for j in range(len(rates))]
        ax.bar(xs, ys, w, color=color, label=label, zorder=3)
        for x, y in zip(xs, ys):
            ax.text(x, y, f"{y:,.0f} ms" if y >= 10 else f"{y:.1f} ms", ha="center", va="bottom", fontsize=9, color=TEXT)
    ax.set_xticks(range(len(rates)))
    ax.set_xticklabels([f"{r} transfers/s" for r in rates], color=TEXT)
    ax.set_title(title, loc="left", fontsize=13, fontweight="bold", color=TEXT, pad=10)
    ax.set_ylabel("milliseconds", color=MUTED)
    ax.grid(axis="y", color=GRID)
    ax.set_axisbelow(True)
    ax.tick_params(colors=MUTED, length=0)
    for side in ("top", "right", "left"):
        ax.spines[side].set_visible(False)
    ax.set_ylim(0, ax.get_ylim()[1] * 1.1)
handles, labels = axes[0].get_legend_handles_labels()
fig.legend(handles, labels, loc="upper right", ncol=2, frameon=False, fontsize=10)
fig.text(0.01, 0.01, "everyone paying one merchant, 10% retries, median of 3 runs of 30s, app + postgres + kafka + k6 on one 2-core VM",
         color=MUTED, fontsize=8.5)
fig.tight_layout(rect=(0, 0.04, 1, 0.92))
out = os.path.join(HERE, "..", "docs", "images", "hot-account.png")
fig.savefig(out, facecolor="white")
print("wrote", os.path.normpath(out))


# pessimistic vs optimistic (load/locking.sh)
def locking_median(mode, workload):
    runs = []
    for f in glob.glob(os.path.join(HERE, "results", f"locking-{mode}-{workload}-r*.json")):
        d = json.load(open(f))["metrics"]["http_req_duration"]
        runs.append((d["p(99)"], d["p(50)"]))
    runs.sort()
    return runs[len(runs) // 2] if runs else None


if locking_median("pessimistic", "spread"):
    fig, axes = plt.subplots(1, 2, figsize=(10, 4.2), dpi=160)
    panels = [("spread", "Customers paying each other (rare conflicts)"), ("hot", "Everyone paying one merchant")]
    for ax, (workload, title) in zip(axes, panels):
        w = 0.36
        for i, (mode, color) in enumerate([("pessimistic", BLUE), ("optimistic", "#f47230")]):
            p99, p50 = locking_median(mode, workload)
            xs = [0 + (i - 0.5) * (w + 0.02), 1 + (i - 0.5) * (w + 0.02)]
            ax.bar(xs, [p50, p99], w, color=color, label=f"{mode} locking", zorder=3)
            for x, y in zip(xs, [p50, p99]):
                ax.text(x, y, f"{y:,.0f} ms" if y >= 10 else f"{y:.1f} ms", ha="center", va="bottom", fontsize=9, color=TEXT)
        ax.set_xticks([0, 1])
        ax.set_xticklabels(["p50", "p99"], color=TEXT)
        ax.set_title(title, loc="left", fontsize=12, fontweight="bold", color=TEXT, pad=10)
        ax.set_ylabel("milliseconds", color=MUTED)
        ax.grid(axis="y", color=GRID)
        ax.set_axisbelow(True)
        ax.tick_params(colors=MUTED, length=0)
        for side in ("top", "right", "left"):
            ax.spines[side].set_visible(False)
        ax.set_ylim(0, ax.get_ylim()[1] * 1.1)
    handles, labels = axes[0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="upper right", ncol=2, frameon=False, fontsize=10)
    fig.text(0.01, 0.01, "300 transfers/s, 10% retries, median of 3 runs of 30s after a warmup, same 2-core VM. "
             "each panel has its own scale", color=MUTED, fontsize=8.5)
    fig.tight_layout(rect=(0, 0.04, 1, 0.92))
    out = os.path.join(HERE, "..", "docs", "images", "locking.png")
    fig.savefig(out, facecolor="white")
    print("wrote", os.path.normpath(out))
