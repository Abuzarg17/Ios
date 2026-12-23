#!/bin/sh
# Builds and runs the checks of the PDF tools with plain swiftc (no iOS SDK needed): splitting, names,
# passwords, and PrintJet's own reading and writing of PDF objects (Sources/PrintJet/Pdf). What needs
# PDFKit or pictures is checked in the simulator.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-pdf-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Pdf/PdfRules.swift $s/Pdf/PdfRaw.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfBinder.swift $s/Pdf/PdfStamps.swift $s/Pdf/PdfPictures.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/PdfChecks/main.swift
"$out" "$@"
