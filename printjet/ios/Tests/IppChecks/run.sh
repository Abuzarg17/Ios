#!/bin/sh
# Checks the IPP messages, Cancel print's outcomes and the raster encoders (plain swiftc, no iOS
# SDK needed), then, when kotlinc is on PATH, writes the same pages with the Android app's
# Raster.kt and checks the files are byte for byte the same.
#   Tests/IppChecks/run.sh
set -e
cd "$(dirname "$0")/../.."
tmp="${TMPDIR:-/tmp}/printjet-ipp-checks"
rm -rf "$tmp" && mkdir -p "$tmp/swift" "$tmp/android"
swiftc -O -o "$tmp/checks" Sources/PrintJet/Models.swift Sources/PrintJet/IPP/IppMessage.swift \
  Sources/PrintJet/IPP/IppPrinterInfo.swift Sources/PrintJet/IPP/InkSupply.swift Sources/PrintJet/IPP/Raster.swift Sources/PrintJet/IPP/StopReport.swift \
  Tests/IppChecks/main.swift
"$tmp/checks" "$tmp/swift"

android=../app/app/src/main/java/app/printjet/Raster.kt
if command -v kotlinc >/dev/null 2>&1 && [ -f "$android" ]; then
  kotlinc -nowarn "$android" Tests/IppChecks/AndroidRaster.kt \
    -include-runtime -d "$tmp/android.jar" 2>/dev/null
  java -cp "$tmp/android.jar" AndroidRasterKt "$tmp/android"
  n=0
  for f in "$tmp"/android/*; do
    cmp "$f" "$tmp/swift/$(basename "$f")"
    n=$((n + 1))
  done
  test "$n" -gt 0
  echo "raster parity: $n files byte-identical to the Android encoder"
else
  echo "raster parity: skipped (needs kotlinc and the Android app's Raster.kt)"
fi
