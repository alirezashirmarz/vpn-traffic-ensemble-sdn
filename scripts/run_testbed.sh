#!/usr/bin/env bash
# Measures online accuracy and decision delay in Floodlight. Run after scripts/run_all.sh.
#
#   sudo scripts/run_testbed.sh run-full /path/to/floodlight
#
# Needs Mininet, Open vSwitch, tcpreplay and a Floodlight v1.2 checkout. Uses the models of
# seed 1 trained with the capture split, and replays only captures those models have not seen.
# Settings: SECONDS_PER_CAPTURE (default 120), MODELS, USERSPACE=1 without the OVS kernel module.
set -euo pipefail
[ $# -eq 2 ] || { sed -n '2,10p' "$0"; exit 1; }
[ "$(id -u)" = 0 ] || { echo "run as root" >&2; exit 1; }
cd "$(dirname "$0")/.."
RUN=${1%/}
FL=$(cd "$2" && pwd)
LIMIT=${SECONDS_PER_CAPTURE:-120}
MODELS=${MODELS:-"DT-A RF-A RF+SVM+DT-A DT-B RF-B RF+SVM+DT-B"}
P=$RUN/parts/capture-seed1
T=$RUN/testbed
[ -f "$P/test_captures-seed1.txt" ] || { echo "run scripts/run_all.sh first" >&2; exit 1; }
[ -f build/vpn-ensemble-floodlight.jar ] || LIB=lib FLOODLIGHT="$FL" ./build.sh
mkdir -p "$T"
# Only held-out captures, cut to the first seconds, headers only, all flows kept.
awk -F, 'NR==FNR {held[$0]; next} FNR==1 || ($1 in held)' "$P/test_captures-seed1.txt" \
  "$RUN/manifest.csv" > "$RUN/test-manifest.csv"
java -cp build/vpn-ensemble.jar org.vpnensemble.core.SampleCaptures "$RUN/test-manifest.csv" \
  "$T/captures" 0 0 1 600 "$LIMIT"
java -cp build/vpn-ensemble.jar org.vpnensemble.core.ExtractFeatures "$T/captures/manifest.csv" \
  "$T/features" > "$T/extract.txt"
CP="build/vpn-ensemble-floodlight.jar:build/vpn-ensemble.jar:$FL/target/bin:$(printf '%s:' lib/*.jar "$FL"/lib/*.jar)"
C=
trap '[ -z "$C" ] || kill "$C" 2>/dev/null || true' EXIT
for m in $MODELS; do
  echo "capture,flow_key,truth,label,observation_ms,queue_us,inference_us,rule_send_us,rule_activation_us,decision_total_ms,packets_before_active" > "$T/$m.csv"
  tail -n +2 "$T/captures/manifest.csv" | cut -d, -f1 | while read -r capture; do
    echo "$m $capture"
    sed -e "s#^\(org.vpnensemble.*modelFile=\).*#\1$P/model-$m-seed1.bin#" \
        -e "s#^\(org.vpnensemble.*logFile=\).*#\1$T/decisions.csv#" \
        -e "s#^\(.*dbPath=\).*#\1$T/sync/#" config/floodlight-ensemble.properties > "$T/f.properties"
    rm -f "$T/decisions.csv"
    java -cp "$CP" net.floodlightcontroller.core.Main -cf "$T/f.properties" > "$T/floodlight.log" 2>&1 &
    C=$!
    for _ in $(seq 60); do (echo > /dev/tcp/127.0.0.1/6653) 2>/dev/null && break; sleep 1; done
    python3 scripts/testbed.py ${USERSPACE:+--userspace} "$T/captures/$capture" > "$T/mininet.log" 2>&1 < /dev/null ||
      { echo "testbed failed, see $T/mininet.log" >&2; kill "$C"; exit 1; }
    sleep 1
    kill "$C"; wait "$C" 2>/dev/null || true
    python3 scripts/score_online.py "$T/decisions.csv" "$T/features/flows.csv" "$capture" "$T/$m.csv" \
      >> "$T/scores.txt" 2>&1 || echo "no flow with ten packets in the first $LIMIT s"
  done
done
python3 scripts/summarize_online.py "$T" $MODELS | tee "$T/online.md"
tar czf "$RUN-testbed.tar.gz" "$T"/*.csv "$T/online.md" "$T/captures/manifest.csv"
echo "Finished. Send $RUN-testbed.tar.gz"
