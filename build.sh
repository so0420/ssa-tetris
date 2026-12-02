#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build/classes
find build/classes -type f -name '*.class' -delete
find src -type f -name '*.java' > build/sources.list
javac --release 17 -encoding UTF-8 -d build/classes @build/sources.list
jar --create --file tetris2026.jar --main-class Main -C build/classes .
echo "Built tetris2026.jar"
