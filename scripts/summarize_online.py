#!/usr/bin/env python3
"""Table of online accuracy and delay components: summarize_online.py TESTBED_DIR MODEL..."""
import csv
import statistics
import sys

COLUMNS = ("observation_ms", "queue_us", "inference_us", "rule_send_us", "rule_activation_us",
           "decision_total_ms", "packets_before_active")

print("Median [95th percentile] over decided flows.\n")
print("| Model | Flows | Undecided | Accuracy (%) | " + " | ".join(COLUMNS) + " |")
print("|" + " --- |" * (4 + len(COLUMNS)))
for m in sys.argv[2:]:
    rows = list(csv.DictReader(open(f"{sys.argv[1]}/{m}.csv")))
    done = [r for r in rows if r["label"]]
    if not done:
        print(f"| {m} | {len(rows)} | {len(rows)} |" + " - |" * (1 + len(COLUMNS)))
        continue
    cells = []
    for c in COLUMNS:
        v = sorted(float(r[c]) for r in done)
        cells.append(f"{statistics.median(v):.1f} [{v[min(len(v) - 1, int(.95 * len(v)))]:.1f}]")
    acc = 100 * sum(r["label"] == r["truth"] for r in rows) / len(rows)
    print(f"| {m} | {len(rows)} | {len(rows) - len(done)} | {acc:.1f} | " + " | ".join(cells) + " |")
