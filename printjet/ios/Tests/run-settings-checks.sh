#!/bin/sh
# Builds and runs the checks for which print settings a new document keeps (PrintOptions.forNewDocument
# in Models.swift) with plain swiftc (no iOS SDK needed).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-settings-checks"
swiftc -o "$out" Sources/PrintJet/Models.swift Tests/SettingsChecks/main.swift
"$out"
