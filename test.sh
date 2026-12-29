#!/usr/bin/env bash
# Runs the tests against ./build. Needs LIB as in build.sh, JUNIT = junit and hamcrest jars.
set -euo pipefail
cd "$(dirname "$0")"
: "${LIB:?}" "${JUNIT:?set JUNIT to a colon-separated list: junit jar, hamcrest jar}"
CP="build/classes:$(printf '%s:' "$LIB"/*.jar)$JUNIT"
mkdir -p build/test
javac -nowarn --release 8 -Xlint:-options -cp "$CP" -d build/test $(find src/test -name '*.java')
java -cp "build/test:$CP" org.junit.runner.JUnitCore org.vpnensemble.PipelineTest
if [ -n "${FLOODLIGHT:-}" ]; then
  FCP="build/test:build/floodlight:$CP:$FLOODLIGHT/target/bin:$(printf '%s:' "$FLOODLIGHT"/lib/*.jar)"
  javac -nowarn --release 8 -Xlint:-options -cp "$FCP" -d build/test $(find floodlight/test -name '*.java')
  java -cp "$FCP" org.junit.runner.JUnitCore org.vpnensemble.controller.ModuleTest
fi
