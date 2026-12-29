#!/usr/bin/env python3
"""Summaries of the controller measurements.

usage: summarize_online.py TESTBED_DIR MODEL...              tables for the paper
       summarize_online.py --load TESTBED_DIR MODEL RATE N   one line of load.csv
"""
import collections
import csv
import os
import re
import statistics
import sys

COLUMNS = ("observation_ms", "queue_us", "inference_us", "rule_send_us", "rule_activation_us",
           "decision_total_ms", "packets_before_active")
SECONDS = 20  # length of the load traces


def p95(v):
    v = sorted(v)
    return v[min(len(v) - 1, int(.95 * len(v)))]


def load(root, model, rate, n):
    rows = list(csv.DictReader(open(f"{root}/decisions.csv"))) if os.path.exists(f"{root}/decisions.csv") else []
    took = re.findall(r"sent in ([\d.]+) seconds", open(f"{root}/mininet.log").read())
    q, d = [float(r["queue_us"]) for r in rows], [float(r["decision_total_ms"]) for r in rows]
    stats = [f"{f(v):.3f}" for v in (q, d) for f in (statistics.median, p95)] if rows else [""] * 4
    print(",".join([model, rate, n, str(int(rate) * SECONDS), took[-1] if took else "", str(len(rows)), *stats]))


def main():
    if sys.argv[1] == "--load":
        return load(*sys.argv[2:])
    root = sys.argv[1]
    print("## Online decisions\n\nMedian [95th percentile] over decided flows.\n")
    print("| Model | Flows | Undecided | Accuracy (%) | " + " | ".join(COLUMNS) + " |")
    print("|" + " --- |" * (4 + len(COLUMNS)))
    for m in sys.argv[2:]:
        rows = list(csv.DictReader(open(f"{root}/{m}.csv")))
        done = [r for r in rows if r["label"]]
        if not done:
            print(f"| {m} | {len(rows)} | {len(rows)} |" + " - |" * (1 + len(COLUMNS)))
            continue
        cells = [f"{statistics.median(v):.1f} [{p95(v):.1f}]"
                 for v in ([float(r[c]) for r in done] for c in COLUMNS)]
        acc = 100 * sum(r["label"] == r["truth"] for r in rows) / len(rows)
        print(f"| {m} | {len(rows)} | {len(rows) - len(done)} | {acc:.1f} | " + " | ".join(cells) + " |")
    groups = collections.defaultdict(list)
    for r in csv.DictReader(open(f"{root}/load.csv")):
        groups[r["model"], int(r["rate"])].append(r)
    print("\n## Load\n\nMean over repeats. A replay longer than the trace means that the sender, not the "
          "controller, was the limit.\n")
    print("| Model | New flows/s | Replay (s) | Decided (%) | Median queue (ms) | 95th queue (ms) | "
          "Median decision (ms) | 95th decision (ms) |\n|" + " --- |" * 8)
    for (m, rate), rows in groups.items():
        def mean(c, k=1.0):
            v = [float(r[c]) for r in rows if r[c]]
            return f"{k * statistics.mean(v):.2f}" if v else "-"
        decided = 100 * sum(int(r["decided"]) for r in rows) / sum(int(r["offered"]) for r in rows)
        print(f"| {m} | {rate} | {mean('tcpreplay_seconds')} | {decided:.1f} | {mean('queue_us_p50', .001)} | "
              f"{mean('queue_us_p95', .001)} | {mean('decision_ms_p50')} | {mean('decision_ms_p95')} |")


if __name__ == "__main__":
    main()
