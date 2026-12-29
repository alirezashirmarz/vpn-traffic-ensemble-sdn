#!/usr/bin/env python3
"""Join the controller's decision log with ground truth and summarise accuracy and delay.

usage: score_online.py decisions.csv flows.csv CAPTURE [rows.csv]

CAPTURE is the manifest path of the replayed capture; use one decision log per capture, because
5-tuples may repeat between captures. Flows with ten or more packets but no decision are errors. With rows.csv, one line per flow is
appended there for pooling over captures.
"""
import csv
import statistics
import sys

COLUMNS = ("observation_ms", "queue_us", "inference_us", "rule_send_us", "rule_activation_us",
           "decision_total_ms", "packets_before_active")


def main():
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    truth, ambiguous = {}, set()
    for r in csv.DictReader(open(sys.argv[2])):
        if r["capture"] == sys.argv[3] and int(r["packets"]) >= 10:
            if r["flow_key"] in truth:
                ambiguous.add(r["flow_key"])  # same 5-tuple reused after the idle timeout
            truth[r["flow_key"]] = f'{r["vpn"]}_{r["app"]}'
    if not truth:
        sys.exit(f"no flows with ten packets for capture {sys.argv[3]}")
    decided = {}
    for r in csv.DictReader(open(sys.argv[1])):
        decided.setdefault(r["flow_key"], r)
    keys = [k for k in truth if k not in ambiguous]
    ok = sum(k in decided and decided[k]["label"] == truth[k] for k in keys)
    print(f"flows {len(keys)}, undecided {sum(k not in decided for k in keys)}, "
          f"reused 5-tuples left out {len(ambiguous)}")
    if keys:
        print(f"online first-ten-packet accuracy {ok / len(keys):.4f}")
    if len(sys.argv) == 5:
        with open(sys.argv[4], "a", newline="") as f:
            w = csv.writer(f, lineterminator="\n")
            for k in keys:
                d = decided.get(k, {})
                w.writerow([sys.argv[3], k, truth[k], d.get("label", "")] + [d.get(c, "") for c in COLUMNS])
    rows = [decided[k] for k in keys if k in decided]
    if not rows:
        return
    print(f'{"":24}{"median":>12}{"p95":>12}{"max":>12}')
    for c in COLUMNS:
        v = sorted(float(r[c]) for r in rows)
        p95 = v[min(len(v) - 1, int(0.95 * len(v)))]
        print(f"{c:24}{statistics.median(v):12.3f}{p95:12.3f}{v[-1]:12.3f}")


if __name__ == "__main__":
    main()
