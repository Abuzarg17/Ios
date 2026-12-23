#!/bin/sh
# Builds and runs the checks of Sign and Watermark with plain swiftc (no iOS SDK needed): finding
# signatures in made-up pictures, lines drawn with the finger, what stands on pages, and what is written
# into the PDF.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-sign-checks"
s=Sources/PrintJet
swiftc -O -swift-version 5 -o "$out" $s/Sign/SignatureInk.swift $s/Sign/SignatureFinder.swift $s/Sign/SignatureStamps.swift $s/Sign/SignatureHand.swift $s/Sign/SignatureFrame.swift $s/Sign/WatermarkLook.swift $s/Sign/SignatureLoss.swift $s/Sign/SignaturePdf.swift $s/Tools/Corners.swift $s/Tools/Argb.swift $s/Tools/ZoomPlace.swift \
  $s/Pdf/PdfRules.swift $s/Pdf/PdfRaw.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfBinder.swift $s/Pdf/PdfStamps.swift $s/Pdf/PdfPictures.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/SignChecks/Paper.swift Tests/SignChecks/main.swift
"$out" "$@"
