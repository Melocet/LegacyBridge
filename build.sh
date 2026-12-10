#!/usr/bin/env bash
# Builds LegacyBridge-<version>.jar: one jar for Velocity and Paper (Java 21+).
# Compiles against a local Velocity jar and a Paper server folder (run Paper once so it unpacks its
# libraries): VELOCITY=... PAPER=... override them.
set -euo pipefail
cd "$(dirname "$0")"
VERSION=1.0.0
JDK=${JDK:-/c/we/jdk-25.0.4.1+1/bin}
VELOCITY=${VELOCITY:-/c/we/stage-proxy-bot/velocity.jar}
PAPER=${PAPER:-/c/we/t264/Creative}
PAPER_JAR=$(ls "$PAPER"/versions/*/paper-*.jar | sort | tail -1)
SEP=":"; case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) SEP=";";; esac
w() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }
CP="$(w "$VELOCITY")$SEP$(w "$PAPER_JAR")"
API=$(find "$PAPER/libraries/io/papermc/paper/paper-api" -name 'paper-api-*.jar' | sort | tail -1)
CP="$CP$SEP$(w "$API")"
for j in $(find "$PAPER/libraries" -name '*.jar' ! -path '*paper-api*'); do CP="$CP$SEP$(w "$j")"; done
BSTATS="lib/bstats-bukkit-3.2.1.jar lib/bstats-base-3.2.1.jar"      # bStats (MIT), shaded and relocated below
for j in $BSTATS; do CP="$CP$SEP$(w "$j")"; done
rm -rf out && mkdir -p out/classes
find src -name '*.java' > out/sources.txt
"$JDK/javac" --release 21 -proc:none -Xlint:all -Xlint:-serial -Xlint:-processing -Xlint:-options -Xlint:-classfile -d out/classes -cp "$CP" @out/sources.txt
mkdir -p out/bstats out/classes/com/melocet/legacybridge/libs
for j in $BSTATS; do (cd out/bstats && "$JDK/jar" -xf "../../$j"); done
cp -r out/bstats/org/bstats out/classes/com/melocet/legacybridge/libs/bstats
python tools/relocate.py out/classes org/bstats/ com/melocet/legacybridge/libs/bstats/
for f in res/*; do sed "s/\${version}/$VERSION/g" "$f" > "out/classes/$(basename "$f")"; done
cp LICENSE out/classes/LICENSE 2>/dev/null || true
"$JDK/jar" --create --file "LegacyBridge-$VERSION.jar" -C out/classes .
echo "built LegacyBridge-$VERSION.jar"
