#!/bin/sh
# Builds and runs the page-layout checks with plain swiftc (no iOS SDK needed).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-imposition-checks"
swiftc -o "$out" Sources/PrintJet/Models.swift Sources/PrintJet/Imposition.swift Sources/PrintJet/Passport/PassportModel.swift Sources/PrintJet/Passport/Camera/CameraAlignment.swift Tests/ImpositionChecks/main.swift
"$out"
