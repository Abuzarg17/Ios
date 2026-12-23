#!/bin/sh
# Builds and runs the checks of the frame over a picture, of zooming and of colours with plain swiftc
# (no iOS SDK needed): Sources/PrintJet/Tools/Corners.swift, ZoomPlace.swift and Argb.swift.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-frame-checks"
s=Sources/PrintJet/Tools
swiftc -swift-version 5 -o "$out" $s/Corners.swift $s/ZoomPlace.swift $s/Argb.swift Tests/FrameChecks/main.swift
"$out" "$@"
