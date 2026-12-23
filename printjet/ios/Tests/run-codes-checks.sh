#!/bin/sh
# Builds and runs the checks of the QR code tool with plain swiftc (no iOS SDK needed): what a code's text
# means, with broken and hostile ones, which looks of the camera count, and where the frame is
# (Sources/PrintJet/Codes). Reading codes needs an iPhone (Tools/ToolChecks.swift).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-codes-checks"
s=Sources/PrintJet/Codes
swiftc -swift-version 5 -o "$out" $s/CodeLinks.swift $s/CodeAct.swift Tests/CodesChecks/main.swift
"$out"
