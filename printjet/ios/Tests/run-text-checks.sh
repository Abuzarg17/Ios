#!/bin/sh
# Builds and runs the checks of reading text with plain swiftc (no iOS SDK needed): Word, PowerPoint
# and OpenDocument files, web pages, and the lines found in a picture (Sources/PrintJet/Text).
# Text in PDFs and pictures needs the iPhone's own frameworks and is checked in the simulator.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-text-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Text/OfficeText.swift $s/Text/PlainText.swift $s/Word/ZipArchive.swift $s/Word/DocxWriter.swift \
  Tests/WordChecks/Inflate.swift Tests/TextChecks/main.swift
"$out" "$@"
