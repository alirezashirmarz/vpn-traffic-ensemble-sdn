#!/usr/bin/env python3
"""Gradient boosting and a small neural network on the splits of the Java experiment (scenario B).

usage: baselines.py FEATURES_DIR SPLIT_DIR OUT.csv [max_groups=50]

SPLIT_DIR holds split-seedN.csv files, searched recursively. Settings are fixed, not tuned.
  LightGBM           43 group features, all groups, like the Weka models
  LightGBM-sequence  signed length and gap of the first ten packets, one row per flow
  MLP-sequence       the same input, two hidden layers
"""
import csv
import pathlib
import re
import sys
import time

import lightgbm
import numpy as np
import pandas as pd
from sklearn.metrics import f1_score
from sklearn.neural_network import MLPClassifier
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler
from sklearn.utils.class_weight import compute_sample_weight


def booster(seed):
    return lightgbm.LGBMClassifier(n_estimators=200, class_weight="balanced", random_state=seed,
                                   verbose=-1)


def fit(name, model, x, y):
    t = time.perf_counter()
    if name.startswith("MLP"):
        model.fit(x, y, mlpclassifier__sample_weight=compute_sample_weight("balanced", y))
    else:
        model.fit(x, y)
    return time.perf_counter() - t


def main():
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    features, splits = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
    limit = int(sys.argv[4]) if len(sys.argv) == 5 else 50
    kinds = {"capture": str, "flow_id": str, "vpn": "category", "app": "category"}
    g = pd.read_csv(features / "groups.csv", dtype={**kinds, **dict.fromkeys([], None)})
    s = pd.read_csv(features / "sequences.csv", dtype=kinds)
    for d in (g, s):
        d["y"] = d["vpn"].astype(str) + "_" + d["app"].astype(str)
    if limit:  # the groups that GroupTable.load keeps
        n = g.groupby("flow_id")["group"].transform("size").to_numpy()
        i = g["group"].to_numpy()
        k = -(-i * limit // n)  # smallest k with k*n/limit >= i
        g = g[(n <= limit) | ((k < limit) & (k * n // limit == i))]
    gx = [c for c in g.columns if c not in ("capture", "flow_id", "group", "vpn", "app", "y")]
    sx = [c for c in s.columns if re.fullmatch(r"(len|gap)\d+", c) and c != "gap0"]
    seq = s[sx].copy()
    for c in seq.columns:
        if c.startswith("gap"):
            seq[c] = np.log10(seq[c] + 1e-6)
    with open(sys.argv[3], "w", newline="") as out:
        w = csv.writer(out, lineterminator="\n")
        w.writerow(["seed", "model", "test_flow_accuracy", "test_first_group_accuracy",
                    "test_macro_f1", "test_first_group_macro_f1", "test_flows", "train_seconds",
                    "inference_us"])
        for f in sorted(splits.rglob("split-seed*.csv")):
            seed = int(re.search(r"seed(\d+)\.csv", f.name)[1])
            part = pd.read_csv(f, dtype=str).set_index("flow_id")["set"]
            gs, ss = g["flow_id"].map(part), s["flow_id"].map(part)
            for name, model, x, d, member in (
                    ("LightGBM", booster(seed), g[gx], g, gs),
                    ("LightGBM-sequence", booster(seed), seq, s, ss),
                    ("MLP-sequence", make_pipeline(StandardScaler(), MLPClassifier(
                        (128, 64), max_iter=200, random_state=seed)), seq, s, ss)):
                train, test = (member == "train").to_numpy(), (member == "test").to_numpy()
                seconds = fit(name, model, x[train], d["y"][train])
                y, p = d["y"][test].to_numpy(), model.predict(x[test])
                one = x[test].iloc[[0]]
                t = time.perf_counter()
                for _ in range(50):
                    model.predict(one)
                micros = (time.perf_counter() - t) / 50 * 1e6
                ids = d["flow_id"][test]
                weight = 1 / ids.map(ids.value_counts()).to_numpy()
                first = (d["group"][test] == 0).to_numpy() if "group" in d else np.ones(len(y), bool)
                present = sorted(set(y))
                acc = float(np.sum((y == p) * weight) / weight.sum()) if "group" in d else ""
                mf = f1_score(y, p, labels=present, average="macro", sample_weight=weight,
                              zero_division=0) if "group" in d else ""
                w.writerow([seed, name, acc, float(np.mean((y == p)[first])), mf,
                            f1_score(y[first], p[first], labels=present, average="macro",
                                     zero_division=0), ids.nunique(), round(seconds, 3),
                            round(micros, 1)])
                out.flush()
                print(f"seed {seed} {name}: first-group accuracy {np.mean((y == p)[first]):.4f}")


if __name__ == "__main__":
    main()
