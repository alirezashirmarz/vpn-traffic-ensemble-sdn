#!/usr/bin/env bash
# Additional offline experiments. Run after scripts/run_all.sh.
#
#   scripts/run_extra.sh run-full [run-vnat-full]
#
# 1. gradient boosting and a small neural network on the same splits (Python)
# 2. number of packets per decision: 3, 5, 10, 15, 20
# 3. ablation of ensemble members, principal component analysis and feature families
# 4. with a second run folder: train on one dataset, test on the other, both ways
# Safe to restart. Settings: MEM (default 12g).
set -euo pipefail
[ $# -ge 1 ] || { sed -n '2,12p' "$0"; exit 1; }
cd "$(dirname "$0")/.."
RUN=${1%/}
OTHER=${2:-}
OTHER=${OTHER%/}
MEM=${MEM:-12g}
CP="build/vpn-ensemble.jar:$(printf '%s:' lib/*.jar)"
[ -f "$RUN/features/done" ] || { echo "run scripts/run_all.sh first" >&2; exit 1; }
SEEDS=$(ls "$RUN"/parts | sed -n 's/^capture-seed//p' | sort -n | paste -sd,)
GROUPS_PER_FLOW=$(sed -n 's/^max-groups=//p' "$RUN"/parts/capture-seed1/config.txt)
X=$RUN/extra
mkdir -p "$X"
experiment() { # name, options
  local out="$X/$1"; shift
  [ -f "$out/done" ] && return 0
  echo "$(date '+%F %T') ${out#"$X"/}"
  java -Xmx"$MEM" -cp "$CP" org.vpnensemble.ml.Experiment --out "$out" --folds 0 --split capture \
    --scenarios B --seeds "$SEEDS" --max-groups "$GROUPS_PER_FLOW" "$@" > "$out.log" 2>&1 ||
    { echo "FAILED, see $out.log" >&2; exit 1; }
  touch "$out/done"
}

if [ ! -f "$X/baselines.csv" ]; then
  if [ ! -x "$X/venv/bin/python" ]; then
    python3 -m venv "$X/venv"
    "$X/venv/bin/pip" install -q numpy pandas scikit-learn lightgbm
  fi
  "$X/venv/bin/pip" freeze > "$X/python-packages.txt"
  mkdir -p "$X/splits"
  for d in "$RUN"/parts/capture-seed*/; do cp "$d"split-seed*.csv "$X/splits/"; done
  "$X/venv/bin/python" scripts/baselines.py "$RUN/features" "$X/splits" "$X/baselines.csv.tmp" "$GROUPS_PER_FLOW"
  mv "$X/baselines.csv.tmp" "$X/baselines.csv"
fi

for n in 3 5 10 15 20; do
  if [ ! -f "$X/features-$n/done" ]; then
    java -Xmx"$MEM" -cp "$CP" org.vpnensemble.core.ExtractFeatures "$RUN/manifest.csv" "$X/features-$n" 600 $n 20 > "$X/extract-$n.log" 2>&1
    touch "$X/features-$n/done"
  fi
  experiment "packets-$n" --groups "$X/features-$n/groups.csv" --packets $n --models DT,RF,RF+SVM+DT
done

experiment ablation-members --groups "$RUN/features/groups.csv" --models RF+SVM,RF+DT,SVM+DT,RF+SVM+DT
experiment ablation-with-pca --groups "$RUN/features/groups.csv" --models SVM,RF,NB,LR,DT,RF+SVM+DT --components 23
for f in timing length direction flags; do
  experiment "ablation-no-$f" --groups "$RUN/features/groups.csv" --models RF,RF+SVM+DT --without $f
done

if [ -n "$OTHER" ]; then
  M=DT,RF,LR,RF+SVM+DT
  experiment cross-to-other --groups "$RUN/features/groups.csv" --test-groups "$OTHER/features/groups.csv" --models $M
  experiment cross-from-other --groups "$OTHER/features/groups.csv" --test-groups "$RUN/features/groups.csv" --models $M
fi
python3 scripts/summarize_extra.py "$RUN" > "$X/extra.md"
tar czf "$RUN-extra.tar.gz" "$X"/extra.md "$X"/baselines.csv "$X"/python-packages.txt "$X"/*/results.csv "$X"/*/per_class.csv "$X"/*/config.txt
echo "Finished. Send $RUN-extra.tar.gz"
