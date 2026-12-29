#!/usr/bin/env bash
# Builds without Maven. LIB must hold weka.jar, mtj.jar, core.jar, arpack_combined.jar.
# With FLOODLIGHT set to a v1.2 checkout, the controller module is built as well.
set -euo pipefail
cd "$(dirname "$0")"
: "${LIB:?set LIB to the folder with the Weka jars}"
rm -rf build && mkdir -p build/classes build/floodlight
W=$(printf '%s:' "$LIB"/*.jar)
javac -nowarn --release 8 -Xlint:-options -cp "$W" -d build/classes $(find src/main -name '*.java')
jar cf build/vpn-ensemble.jar -C build/classes .
if [ -n "${FLOODLIGHT:-}" ]; then
  if [ ! -d "$FLOODLIGHT/target/bin" ]; then
    mkdir -p "$FLOODLIGHT/target/bin"
    javac -nowarn --release 8 -Xlint:none -encoding UTF-8 -cp "$(printf '%s:' "$FLOODLIGHT"/lib/*.jar)" \
      -d "$FLOODLIGHT/target/bin" $(find "$FLOODLIGHT/src/main/java" "$FLOODLIGHT/lib/gen-java" -name '*.java')
    cp -r "$FLOODLIGHT"/src/main/resources/. "$FLOODLIGHT/target/bin/"
  fi
  javac -nowarn --release 8 -Xlint:-options -d build/floodlight \
    -cp "build/classes:$FLOODLIGHT/target/bin:$(printf '%s:' "$FLOODLIGHT"/lib/*.jar)$W" \
    $(find floodlight/src -name '*.java')
  mkdir -p build/floodlight/META-INF/services
  echo org.vpnensemble.controller.EnsembleClassifierModule \
    > build/floodlight/META-INF/services/net.floodlightcontroller.core.module.IFloodlightModule
  jar cf build/vpn-ensemble-floodlight.jar -C build/floodlight .
fi
echo "Built: $(ls build/*.jar | tr '\n' ' ')"
