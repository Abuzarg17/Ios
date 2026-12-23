#!/bin/sh
# Builds and runs the checks of the Share screen's rules with plain swiftc (no iOS SDK needed): formats, ZIP,
# compressing and a password, and what they mean for each other (Sources/PrintJet/ShareTool/ShareRules.swift).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-share-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/ShareTool/ShareRules.swift $s/Eco/EcoLevels.swift $s/Convert/ConvertFormat.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  $s/Pdf/PdfRaw.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfPictures.swift Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/ShareChecks/main.swift
"$out" "$@"
