"""Charts and a summary table for the autoscaling experiment (deploy/kind/spike-experiment.sh).

Usage: python loadtest/plot_spike.py <out.png> <arm>=<run> [<arm>=<run> ...]
  e.g. python loadtest/plot_spike.py docs/images/autoscaling-spike.png fixed=fixed-1 reactive=reactive-1

Reads loadtest/results/spike-<run>.csv.gz (every request, from k6) and spike-<run>-timeline.txt (pods every 5 s).
Time 0 is the moment the sale opened, which is when the spike starts.
"""
import csv
import gzip
import re
import sys
from collections import defaultdict
from datetime import datetime
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

RESULTS = Path(__file__).parent / "results"
BUCKET = 5  # seconds
ANSWERED = {"200", "201", "204", "409"}
COLORS = {"fixed": "#257de0", "reactive": "#f47230", "prescaled": "#00b894"}
LABELS = {"fixed": "fixed: 1 pod", "reactive": "reactive: CPU", "prescaled": "pre-scaled: CPU + sale calendar"}
TEXT, MUTED, GRID = "#191919", "#666666", "#e6e6e6"


def seconds_of_day(clock):
    h, m, s = (int(part) for part in clock.split(":"))
    return h * 3600 + m * 60 + s


def read_timeline(run):
    """Returns (sale opening as seconds of day, [(seconds since opening, ready inventory pods)])."""
    lines = (RESULTS / f"spike-{run}-timeline.txt").read_text(encoding="utf-8").splitlines()
    opened = next(seconds_of_day(line[:8]) for line in lines if "spike starts" in line)
    pods = []
    for line in lines:
        match = re.search(r"inventory=\d+/(\d*)", line)
        if match:
            pods.append((seconds_of_day(line[:8]) - opened, int(match.group(1) or 0)))
    return opened, pods


def read_requests(run, opened):
    """Yields (seconds since opening, step name, status, duration ms) for every request."""
    with gzip.open(RESULTS / f"spike-{run}.csv.gz", "rt", encoding="utf-8", newline="") as file:
        for row in csv.DictReader(file):
            if row["metric_name"] != "http_req_duration":
                continue
            clock = datetime.fromtimestamp(int(float(row["timestamp"]))).strftime("%H:%M:%S")
            yield seconds_of_day(clock) - opened, row["name"], row["status"], float(row["metric_value"])


def p99(values):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(len(ordered) * 0.99))] if ordered else None


def analyse(run):
    opened, pods = read_timeline(run)
    failed_per_bucket = defaultdict(int)
    holds_per_bucket = defaultdict(list)
    totals = defaultdict(int)
    hold_times = []
    for t, name, status, ms in read_requests(run, opened):
        bucket = t // BUCKET * BUCKET
        totals["requests"] += 1
        if status in ANSWERED:
            totals["answered"] += 1
        else:
            failed_per_bucket[bucket] += 1
            totals["shed (503)" if status == "503" else "errors"] += 1
        if name == "hold" and status in ANSWERED:
            holds_per_bucket[bucket].append(ms)
            hold_times.append(ms)
            totals["holds placed" if status == "201" else "seat taken (409)"] += 1
    totals["hold p99 ms"] = round(p99(hold_times) or 0)
    return {
        "pods": pods,
        "failed": sorted((b, n / BUCKET) for b, n in failed_per_bucket.items()),
        "hold_p99": sorted((b, p99(v)) for b, v in holds_per_bucket.items()),
        "totals": totals,
    }


def style(axis, title):
    axis.set_title(title, loc="left", fontsize=11, color=TEXT)
    axis.grid(axis="y", color=GRID, linewidth=0.8)
    axis.set_axisbelow(True)
    for side in ("top", "right"):
        axis.spines[side].set_visible(False)
    for side in ("left", "bottom"):
        axis.spines[side].set_color(GRID)
    axis.tick_params(colors=MUTED, labelsize=9)


def main():
    out = Path(sys.argv[1])
    runs = [arg.split("=", 1) for arg in sys.argv[2:]]
    figure, (pods_axis, failed_axis, latency_axis) = plt.subplots(3, 1, figsize=(9, 8.5), sharex=True)
    style(pods_axis, "Inventory pods ready")
    style(failed_axis, "Requests turned away or failed, per second")
    style(latency_axis, "Hold p99 latency (ms), answered holds")

    seen_arms = set()
    for arm, run in runs:
        data = analyse(run)
        color = COLORS[arm]
        # Repeats of an arm share its color; the legend names each arm once.
        label = LABELS[arm] if arm not in seen_arms else None
        alpha = 1.0 if arm not in seen_arms else 0.45
        seen_arms.add(arm)
        pods_axis.step(*zip(*data["pods"]), where="post", color=color, linewidth=2, alpha=alpha, label=label)
        if data["failed"]:
            failed_axis.plot(*zip(*data["failed"]), color=color, linewidth=2, alpha=alpha)
        if data["hold_p99"]:
            latency_axis.plot(*zip(*data["hold_p99"]), color=color, linewidth=2, alpha=alpha)
        print(f"{arm:10} {run:14} " + "  ".join(f"{k}={v}" for k, v in sorted(data["totals"].items())))

    for axis in (pods_axis, failed_axis, latency_axis):
        axis.axvline(0, color=MUTED, linewidth=1, linestyle=(0, (4, 4)))
    pods_axis.text(1, pods_axis.get_ylim()[1] * 0.92, "sale opens", color=MUTED, fontsize=9)
    # A minute before the opening is enough to show which pods were already there.
    pods_axis.set_xlim(left=-60)
    pods_axis.set_ylim(0, 3.5)
    pods_axis.set_yticks([0, 1, 2, 3])
    failed_axis.set_ylim(bottom=0)
    latency_axis.set_ylim(bottom=0)
    latency_axis.set_xlabel("seconds since the sale opened", color=MUTED, fontsize=9)
    pods_axis.legend(loc="center right", frameon=False, fontsize=9, labelcolor=TEXT)
    figure.tight_layout()
    out.parent.mkdir(parents=True, exist_ok=True)
    figure.savefig(out, dpi=150, facecolor="white")
    print(f"wrote {out}")


if __name__ == "__main__":
    main()
