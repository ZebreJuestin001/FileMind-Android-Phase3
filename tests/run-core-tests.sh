#!/usr/bin/env sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 -d "$OUT" \
  "$ROOT"/nearby-transfer/src/main/java/com/filemind/nearby/core/*.java \
  "$ROOT"/tests/CoreTests.java
java -cp "$OUT" CoreTests
