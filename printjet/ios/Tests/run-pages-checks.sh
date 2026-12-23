#!/bin/sh
# Builds and runs the checks of the Pages tool with plain swiftc (no iOS SDK needed): the order of pages,
# Undo, where numbers and the footer stand, their note in the PDF, the PDFs it writes, what is said before a
# document loses something, and that the data of receipts follow their pages
# (Sources/PrintJet/Pages, Files/LibraryStore.swift). With a folder as KEEP, the PDFs stay there to be looked at.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-pages-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Pages/PagesEdit.swift $s/Pages/PagesOrigins.swift $s/Pages/PagesLosses.swift $s/Sign/SignatureLoss.swift $s/Pages/PagesStamps.swift $s/Pages/PagesPapers.swift $s/Pages/PagesFile.swift $s/Tools/Corners.swift $s/Tools/Argb.swift $s/AI/JSON.swift \
  $s/Pdf/PdfRules.swift $s/Pdf/PdfRaw.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfBinder.swift $s/Pdf/PdfStamps.swift $s/Pdf/PdfPictures.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/PagesChecks/main.swift
"$out" "$@"
