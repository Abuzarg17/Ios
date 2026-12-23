#!/bin/sh
# Builds and runs the checks of Get text with plain swiftc (no iOS SDK needed): lines and tables from
# the places of words, changing tables, languages, details, correcting, the unseen text of PDFs, typed letters over handwriting, and the files made
# (Sources/PrintJet/Text). Reading itself needs the iPhone's Vision and is checked in the simulator.
# "--keep <folder>" leaves the files made there, to open them with other programs.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-gettext-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Text/TextPage.swift $s/Text/TextTable.swift $s/Text/TextLayout.swift $s/Text/TextLanguages.swift $s/Text/TextDetails.swift \
  $s/Text/TextBidi.swift $s/Text/TextUnseen.swift $s/Text/TextFiles.swift $s/Text/TextAI.swift $s/Text/TextEdits.swift $s/Text/TextDraft.swift $s/Text/TextOwn.swift $s/Text/TextDrawn.swift $s/Tools/ToolClaims.swift $s/Text/TextTyped.swift $s/Text/TextFound.swift $s/Text/PlainText.swift $s/Text/OfficeText.swift \
  $s/AI/JSON.swift $s/AI/Markdown.swift $s/Word/DocxWriter.swift $s/Word/ZipArchive.swift $s/Pdf/PdfRaw.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfPictures.swift $s/Pdf/PdfStamps.swift $s/Pdf/PdfBinder.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/GetTextChecks/main.swift
"$out" "$@"
