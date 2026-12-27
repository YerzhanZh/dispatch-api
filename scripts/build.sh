#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/classes
# Some JDK distributions expose the compiler module but no javac launcher.
if command -v javac >/dev/null; then
  compiler=(javac)
else
  compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
fi
mapfile -t sources < <(find src/main/java src/test/java -name '*.java' | sort)
"${compiler[@]}" -encoding UTF-8 -d build/classes "${sources[@]}"
