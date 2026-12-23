#!/bin/sh
# Builds and runs the checks of Convert's logic with plain swiftc (no iOS SDK needed): what belongs
# together on a page, numbers in cells, the ZIP writer and the written Word, Excel and PowerPoint files
# (Sources/PrintJet/Convert). Then other programs open those files: LibreOffice, python-docx, openpyxl,
# python-pptx and pypdf, which have to be there. PDFs, pictures and the web view need an iPhone.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-convert-checks"
made="$out-files"
s=Sources/PrintJet
rm -rf "$made"
mkdir -p "$made"
swiftc -swift-version 5 -o "$out" $s/Convert/ZipWriter.swift $s/Zip/ZipLock.swift $s/Convert/ConvertFormat.swift $s/Convert/ConvertLayout.swift $s/Convert/ConvertCells.swift $s/Convert/ConvertPackage.swift \
  $s/Convert/ConvertDocx.swift $s/Convert/ConvertXlsx.swift $s/Convert/ConvertPptx.swift $s/Convert/ConvertBook.swift $s/Convert/ConvertWay.swift $s/Convert/ConvertKnown.swift $s/Text/TextPage.swift $s/Text/TextTable.swift $s/AI/Markdown.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift $s/Word/ZipArchive.swift $s/Word/DocxWriter.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/ConvertChecks/main.swift $(sh Tests/ZipChecks/stand-in.sh)
python3 Tests/ConvertChecks/book.py "$made"
"$out" "$made"
python3 Tests/ConvertChecks/open.py "$made"
