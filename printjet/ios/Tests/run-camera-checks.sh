#!/bin/sh
# Builds and runs the checks of PrintJet's own camera with plain swiftc (no iOS SDK needed): when the
# paper is big enough, steady and lost, the countdown, the frames, where things lie in the photo, and
# what becomes of the photos, with a made-up camera. The same numbers as CameraRulesTest.kt on Android.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-camera-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -j4 -o "$out" $s/Camera/CameraMode.swift $s/Camera/CameraRules.swift $s/Camera/CameraFrame.swift $s/Camera/CameraModel.swift \
  $s/Tools/Corners.swift $s/DocScan/ScanRaster.swift $s/DocScan/ScanSight.swift $s/DocScan/ScanPaperFinder.swift Tests/CameraChecks/*.swift
"$out"
