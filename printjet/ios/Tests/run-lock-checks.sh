#!/bin/sh
# Builds and runs the checks of PINs, the Safe and the app lock with plain swiftc (no iOS SDK needed):
# Lock/Pins.swift, Lock/LockRules.swift, PrintOrigin.swift, and how Files/LibraryStore.swift keeps the Safe. On Linux it
# needs OpenSSL's and zlib's headers (ZipChecks/stand-in.sh).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-lock-checks"
s=Sources/PrintJet
swiftc -O -swift-version 5 -o "$out" $s/Lock/Pins.swift $s/Lock/LockRules.swift $s/PrintOrigin.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  Tests/LockChecks/main.swift $(sh Tests/ZipChecks/stand-in.sh) -lz
"$out"
