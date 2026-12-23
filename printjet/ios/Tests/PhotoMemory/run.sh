#!/bin/sh
# Memory check for printing 48 MP photos (macOS only: it needs ImageIO). Builds the app's
# imaging code (Sources/PrintJet/Imaging/PhotoSource.swift) with this test, makes a synthetic
# 8064 × 6048 Display P3 photo (HEIC when the Mac can encode it), then prints 10 copies of it to a
# PDF the way the app does and fails if peak memory grows by more than the limit.
# It also measures the old way (whole photos decoded and kept, PDF in memory) for comparison.
set -e
cd "$(dirname "$0")/../.."
work="${TMPDIR:-/tmp}/printjet-photo-memory"
mkdir -p "$work"
xcrun swiftc -O -swift-version 5 -o "$work/photo-memory" Sources/PrintJet/Imaging/PhotoSource.swift Tests/PhotoMemory/main.swift
"$work/photo-memory" make "$work"
"$work/photo-memory" after "$work"
"$work/photo-memory" before "$work" || echo "(the old way failed or ran out of memory)"
