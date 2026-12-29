#!/usr/bin/env python3
"""Tables of the additional experiments: summarize_extra.py RUN_DIR > extra.md"""
import collections
import csv
import pathlib
import statistics
import sys

root = pathlib.Path(sys.argv[1])
extra = root / "extra"


def cell(v, k=100, digits=1):
    v = [float(x) * k for x in v if x != ""]
    if not v:
        return "-"
    return f"{statistics.mean(v):.{digits}f}" + (f" ± {statistics.stdev(v):.{digits}f}" if len(v) > 1 else "")


def by_model(path):
    d = collections.OrderedDict()
    for r in csv.DictReader(open(path)):
        d.setdefault(r["model"], []).append(r)
    return d


def table(title, header, rows):
    print(f"\n## {title}\n\n| " + " | ".join(header) + " |\n|" + " --- |" * len(header))
    for r in rows:
        print("| " + " | ".join(r) + " |")


def col(rows, c, *a):
    return cell([r[c] for r in rows], *a)


print("Mean ± standard deviation over seeds, percent unless stated. Scenario B, capture split.")
table("Baselines", ["Model", "Accuracy", "Macro-F1", "First-group accuracy", "First-group macro-F1",
                    "Training (s)", "Inference (µs)"],
      [[m, col(r, "test_flow_accuracy"), col(r, "test_macro_f1"), col(r, "test_first_group_accuracy"),
        col(r, "test_first_group_macro_f1"), col(r, "train_seconds", 1), col(r, "inference_us", 1)]
       for m, r in by_model(extra / "baselines.csv").items()])

rows = []
for n in (3, 5, 10, 15, 20):
    durations = [float(r["duration"]) for r in csv.DictReader(open(extra / f"features-{n}/groups.csv"))]
    q = statistics.quantiles(durations, n=4)
    for m, r in by_model(extra / f"packets-{n}/results.csv").items():
        rows.append([str(n), str(len(durations)), f"{1000 * q[1]:.1f} [{1000 * q[0]:.1f}, {1000 * q[2]:.1f}]", m,
                     col(r, "test_first_group_accuracy"), col(r, "test_macro_f1")])
table("Packets per decision (flows with 20+ packets)",
      ["Packets", "Flows", "Observation time (ms), median [quartiles]", "Model", "Accuracy", "Macro-F1"], rows)

rows = [["members", m, col(r, "test_flow_accuracy"), col(r, "test_macro_f1")]
        for m, r in by_model(extra / "ablation-members/results.csv").items()]
ref = collections.defaultdict(list)
for r in csv.DictReader(open(root / "results-capture/results.csv")):
    if r["scenario"] == "B" and r["model"] in ("SVM", "RF", "NB", "LR", "DT", "RF+SVM+DT"):
        ref[r["model"]].append(r)
for m, r in ref.items():
    rows.append(["main configuration", m, col(r, "test_flow_accuracy"), col(r, "test_macro_f1")])
for f in ("with-pca", "no-timing", "no-length", "no-direction", "no-flags"):
    for m, r in by_model(extra / f"ablation-{f}/results.csv").items():
        rows.append([f.replace("no-", "without ").replace("with-pca", "PCA, 23 components"), m, col(r, "test_flow_accuracy"), col(r, "test_macro_f1")])
table("Ablation", ["Variant", "Model", "Accuracy", "Macro-F1"], rows)

for name, title in (("cross-to-other", "Train on this dataset, test on the other"),
                    ("cross-from-other", "Train on the other dataset, test on this one")):
    if (extra / name / "results.csv").exists():
        table(title, ["Model", "Classes", "Accuracy", "Macro-F1", "Tunnel-status accuracy"],
              [[m, r[0]["test_classes"], col(r, "test_flow_accuracy"), col(r, "test_macro_f1"),
                col(r, "test_status_accuracy")] for m, r in by_model(extra / name / "results.csv").items()])

flows = [r for r in csv.DictReader(open(root / "features/flows.csv"))]
groups = collections.OrderedDict()
for r in flows:
    groups.setdefault(r["vpn"] + "_" + r["app"], []).append(r)
rows = []
for k, v in [*sorted(groups.items()), ("all", flows)]:
    packets, size = sum(int(r["packets"]) for r in v), sum(int(r["bytes"]) for r in v)
    rows.append([k, str(len(v)), f"{100 * sum(int(r['packets']) >= 10 for r in v) / len(v):.1f}"]
                + [f"{100 * sum(int(r[c + d]) for r in v) / t:.1f}" for d in ("0ms", "10ms", "100ms")
                   for c, t in (("packets_", packets), ("bytes_", size))])
table("Traffic that can be treated by class: share arriving more than D after the tenth packet",
      ["Class", "Flows", "Flows with 10+ packets", "Packets, D=0", "Bytes, D=0", "Packets, D=10 ms",
       "Bytes, D=10 ms", "Packets, D=100 ms", "Bytes, D=100 ms"], rows)
