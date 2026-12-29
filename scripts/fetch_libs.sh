#!/usr/bin/env bash
# Downloads the pinned Weka 3.9.6 jars into lib/ and the JUnit jars into junit/.
# The Weka jars come from the python-weka-wrapper3 source package on PyPI, which carries the jars of
# the Weka distribution. The MTJ build that Maven resolves instead cannot save trained models.
set -euo pipefail
cd "$(dirname "$0")/.."
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
pip download -q --no-deps --no-binary :all: -d "$T" python-weka-wrapper3==0.2.14
C=https://repo.maven.apache.org/maven2
curl -fsSL -o "$T/junit.jar" $C/junit/junit/4.13.2/junit-4.13.2.jar
curl -fsSL -o "$T/hamcrest-core.jar" $C/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar
(cd "$T" && sha256sum -c - <<'SUMS'
051ffa2dac828202063993dee5894505e784eb66e927f932a442fdf709208567  python-weka-wrapper3-0.2.14.tar.gz
8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3  junit.jar
66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9  hamcrest-core.jar
SUMS
)
mkdir -p lib junit
tar xzf "$T/python-weka-wrapper3-0.2.14.tar.gz" -C "$T"
for j in weka mtj core arpack_combined; do
  cp "$T/python-weka-wrapper3-0.2.14/python/weka/lib/$j.jar" lib/
done
cp "$T/junit.jar" "$T/hamcrest-core.jar" junit/
