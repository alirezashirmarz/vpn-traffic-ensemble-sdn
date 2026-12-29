#!/usr/bin/env python3
"""Write the tables of the paper from experiment results.

usage: summarize.py RUN_DIR > tables.md

RUN_DIR holds features/ (groups.csv, flows.csv) and results-*/results.csv.
"""
import collections
import csv
import pathlib
import statistics
import sys

APPS = ["browsing", "email", "chat", "streaming", "filetransfer", "voip", "p2p"]
MODELS = ["SVM", "RF", "NB", "LR", "DT", "RF+SVM+LR", "RF+SVM+DT", "RF+SVM+NB"]


def cell(values, scale=100, digits=1):
    v = [float(x) * scale for x in values if x != ""]
    if not v:
        return "-"
    sd = f" ± {statistics.stdev(v):.{digits}f}" if len(v) > 1 else ""
    return f"{statistics.mean(v):.{digits}f}{sd}"


def row(*c):
    print("| " + " | ".join(str(x) for x in c) + " |")


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = pathlib.Path(sys.argv[1])
    print("## Dataset\n")
    captures, stats = collections.defaultdict(set), collections.defaultdict(lambda: [0, 0, 0])
    for r in csv.DictReader(open(root / "features/flows.csv")):
        k = r["vpn"], r["app"]
        captures[k].add(r["capture"])
        s = stats[k]
        s[0] += 1
        s[1] += int(r["groups"]) > 0
        s[2] += int(r["groups"])
    row("Tunnel", "Application", "Captures", "Flows", "Flows with 10+ packets", "Groups")
    row(*["---"] * 6)
    for k in sorted(stats, key=lambda k: (k[0], APPS.index(k[1]))):
        row(*k, len(captures[k]), *stats[k])
    row("total", "", sum(map(len, captures.values())), *map(sum, zip(*stats.values())))
    for f in sorted(root.glob("results-*/results.csv")):
        rows = list(csv.DictReader(open(f)))
        print(f"\n## {f.parent.name}\n")
        if not rows:
            print("no finished runs")
            continue
        print(f"Seeds: {', '.join(sorted({r['seed'] for r in rows}, key=int))}. Mean ± standard "
              f"deviation, percent unless stated. Test classes: "
              f"{', '.join(sorted({r['test_classes'] for r in rows}))}.\n")
        row("Scenario", "Model", "CV accuracy", "Test accuracy", "Test macro-F1",
            "First-group accuracy", "Tunnel-status accuracy", "Training (s)", "Inference (µs)",
            "Chosen by CV")
        row(*["---"] * 10)
        for sc in "AB":
            for m in MODELS:
                x = [r for r in rows if r["scenario"] == sc and r["model"] == m]
                if x:
                    row(sc, m, *(cell([r[c] for r in x]) for c in (
                        "cv_flow_accuracy", "test_flow_accuracy", "test_macro_f1",
                        "test_first_group_accuracy", "test_status_accuracy")),
                        cell([r["train_seconds"] for r in x], 1),
                        cell([r["inference_us"] for r in x], 1),
                        f"{sum(r['selected'] == 'true' for r in x)}/{len(x)}")


if __name__ == "__main__":
    main()
