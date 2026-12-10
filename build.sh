#!/usr/bin/env bash
# Builds LegacyBridge.jar (no dependencies, Java 21+).
set -euo pipefail
cd "$(dirname "$0")"
JDK=/c/we/jdk-25.0.4.1+1/bin
rm -rf out && mkdir -p out/classes
find src -name '*.java' > out/sources.txt
"$JDK/javac" --release 21 -Xlint:all -Xlint:-serial -d out/classes @out/sources.txt
cp res/* out/classes/                                    # lang.txt: English texts for translation keys
printf 'Main-Class: com.melocet.legacybridge.LegacyBridge\n' > out/manifest.txt
"$JDK/jar" --create --file LegacyBridge.jar --manifest out/manifest.txt -C out/classes .
echo "built LegacyBridge.jar"
