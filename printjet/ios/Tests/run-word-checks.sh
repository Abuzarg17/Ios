#!/bin/sh
# Builds and runs the Word to PDF converter's checks with plain swiftc (no iOS SDK needed): the
# .docx reading and HTML half, which has no UIKit in it. Laying out and printing the pages needs
# WebKit, so that half is checked in the simulator (the "word-checks" demo screen) and on a phone.
# Extra arguments go to the checks ("--dump <folder>" converts the .docx files in a folder).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-word-checks"
w=Sources/PrintJet/Word
swiftc -O -o "$out" \
  $w/XmlTree.swift $w/ZipArchive.swift $w/DocxPackage.swift $w/WordFile.swift $w/HtmlSanitizer.swift \
  $w/WordFonts.swift $w/WordSymbols.swift $w/OmmlMath.swift $w/DocxStyles.swift $w/DocxHtml.swift \
  $w/DocxHtmlParts.swift $w/DocxFurniture.swift $w/DocxWriter.swift $w/WordServe.swift $w/WordChecks.swift \
  Tests/WordChecks/Inflate.swift Tests/WordChecks/main.swift
"$out" "$@"
