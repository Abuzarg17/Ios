#!/bin/sh
# Builds and runs the checks of the ID card tool with plain swiftc (no iOS SDK needed): where cards lie on
# the page, in millimetres in the finished PDF, telling cards from other paper, and the steps with Undo
# (Sources/PrintJet/Cards). With a folder as KEEP, the PDFs stay there. Then pypdf reads them; it has to be
# there, with Pillow. Cutting cards out of photos needs an iPhone (Tools/ToolChecks.swift).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-cards-checks"
made="${KEEP:-$out-files}"
s=Sources/PrintJet
rm -rf "$out-files"
mkdir -p "$made"
python3 Tests/CardsChecks/read.py pictures "$made"
swiftc -swift-version 5 -o "$out" $s/RealSize.swift $s/Cards/IdPage.swift $s/Cards/IdDesk.swift $s/Cards/IdPdf.swift $s/Tools/Corners.swift $s/Tools/Argb.swift \
  $s/Text/PlainText.swift $s/Text/TextPage.swift $s/Text/TextTable.swift $s/Text/TextBidi.swift $s/Text/TextUnseen.swift \
  $s/Pdf/PdfRules.swift $s/Pdf/PdfRaw.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfBinder.swift $s/Pdf/PdfStamps.swift $s/Pdf/PdfPictures.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/CardsChecks/main.swift
"$out" "$made"
python3 Tests/CardsChecks/read.py pdf "$made"
