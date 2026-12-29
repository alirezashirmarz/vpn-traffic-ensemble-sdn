#!/usr/bin/env bash
# Runs every offline experiment of the paper and packs the results.
#
#   scripts/run_all.sh /path/to/ISCXVPN2016 [quick|full]
#
# quick: one seed, 3 folds, 5 groups per flow. Do this first; it shows whether everything works.
# full:  five seeds, 10 folds, 50 groups per flow.
#
# Safe to restart: finished parts are kept. Settings: MEM (Java heap, default 12g), JOBS (parallel
# processes, default 1; each uses MEM), ONLY_SEEDS, SPLITS (an empty list stops after the features), WORK (output folder, default run-quick or run-full).
set -euo pipefail
[ $# -ge 1 ] || { sed -n '2,13p' "$0"; exit 1; }
DATA=$(cd "$1" && pwd)
MODE=${2:-quick}
cd "$(dirname "$0")/.."
MEM=${MEM:-12g}
JOBS=${JOBS:-1}
WORK=${WORK:-run-$MODE}
case $MODE in
  quick) SEEDS="1" FOLDS=3 GROUPS_PER_FLOW=5 ;;
  full) SEEDS="1 2 3 4 5" FOLDS=10 GROUPS_PER_FLOW=50 ;;
  *) echo "mode must be quick or full" >&2; exit 1 ;;
esac
SEEDS=${ONLY_SEEDS-$SEEDS}
SPLITS=${SPLITS-flow capture group}
mkdir -p "$WORK/logs"
[ -f lib/weka.jar ] || scripts/fetch_libs.sh
[ -f build/vpn-ensemble.jar ] || LIB=lib FLOODLIGHT= ./build.sh
CP="build/vpn-ensemble.jar:$(printf '%s:' lib/*.jar)"

if [ ! -f "$WORK/manifest.csv" ]; then
  python3 scripts/make_manifest.py "$DATA" "$WORK/manifest.csv.tmp" | tee "$WORK/logs/manifest.txt"
  mv "$WORK/manifest.csv.tmp" "$WORK/manifest.csv"
fi
[ "$(wc -l < "$WORK/manifest.csv")" -gt 1 ] || { echo "no labelled captures in $DATA" >&2; exit 1; }
if [ ! -f "$WORK/features/done" ]; then
  echo "Extracting features (reads every capture once)..."
  java -Xmx"$MEM" -cp "$CP" org.vpnensemble.core.ExtractFeatures "$WORK/manifest.csv" \
    "$WORK/features" 2>&1 | tee "$WORK/logs/extract.txt"
  touch "$WORK/features/done"
fi

[ -n "$SPLITS" ] || exit 0

one() { # split seed
  local out="$WORK/parts/$1-seed$2"
  [ -f "$out/done" ] && return 0
  echo "$(date '+%F %T') start $1 seed $2"
  java -Xmx"$MEM" -cp "$CP" org.vpnensemble.ml.Experiment --groups "$WORK/features/groups.csv" \
    --out "$out" --seeds "$2" --split "$1" --folds "$FOLDS" --max-groups "$GROUPS_PER_FLOW" \
    --save-model RF:A,DT:A,RF+SVM+DT:A,RF:B,DT:B,RF+SVM+DT:B > "$WORK/logs/$1-seed$2.txt" 2>&1 ||
    { echo "FAILED: $1 seed $2, see $WORK/logs/$1-seed$2.txt" >&2; return 1; }
  touch "$out/done"
  echo "$(date '+%F %T') done  $1 seed $2"
}
export -f one
export WORK MEM CP FOLDS GROUPS_PER_FLOW
status=0
for split in $SPLITS; do for seed in $SEEDS; do echo "$split $seed"; done; done |
  xargs -r -P "$JOBS" -L 1 bash -c 'one "$0" "$1"' || status=1

for split in flow capture group; do
  mkdir -p "$WORK/results-$split"
  for f in results per_class; do
    first=1
    : > "$WORK/results-$split/$f.csv"
    for p in "$WORK/parts/$split"-seed*/"$f.csv"; do
      [ -f "$p" ] || continue
      if [ $first = 1 ]; then cat "$p"; first=0; else tail -n +2 "$p"; fi >> "$WORK/results-$split/$f.csv"
    done
  done
done
python3 scripts/summarize.py "$WORK" > "$WORK/tables.md"
{ uname -a; grep -m1 'model name' /proc/cpuinfo; nproc; free -h; java -version 2>&1; git rev-parse HEAD; } \
  > "$WORK/logs/machine.txt" 2>/dev/null || true
tar czf "$WORK.tar.gz" "$WORK"/tables.md "$WORK"/results-* "$WORK"/logs "$WORK"/manifest.csv \
  "$WORK"/parts/*/config.txt
echo "Finished. Send $WORK.tar.gz"
exit $status
