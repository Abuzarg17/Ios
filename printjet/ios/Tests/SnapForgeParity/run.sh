#!/bin/sh
# Runs SnapForge's own passport code (from a checkout of github.com/abuzar310/snapforge) and the
# Swift port (Sources/PrintJet/Passport/PassportModel.swift) on the same random inputs and
# compares every output: lighting, flood fill, cut-out edge, photo check, sheets, fit, JPEG.
#   Tests/SnapForgeParity/run.sh /path/to/snapforge
# Needs swiftc and node.
set -e
sf="${1:?usage: run.sh /path/to/snapforge}"
cd "$(dirname "$0")/../.."
work="$(mktemp -d)"
swiftc -O -o "$work/port" Sources/PrintJet/Passport/PassportModel.swift Tests/SnapForgeParity/main.swift
cd "$work" && node "$OLDPWD/Tests/SnapForgeParity/parity.js" "$sf" "$work/port"
