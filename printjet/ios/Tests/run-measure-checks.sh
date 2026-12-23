#!/bin/sh
# Builds and runs the checks of Measure with plain swiftc (no iOS SDK needed): photos of a made-up camera
# measured within 0.5 %, the points with + and Undo, how exact a result is said to be, the numbers and
# where everything stands on the drawing (Sources/PrintJet/Measure). The same as MeasureTest.kt on Android.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-measure-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Measure/MeasurePlane.swift $s/Measure/MeasureOutline.swift $s/Measure/MeasureUnit.swift $s/Measure/MeasureDrawing.swift $s/Tools/Corners.swift \
  Tests/MeasureChecks/PinholeCamera.swift Tests/MeasureChecks/main.swift
"$out"
