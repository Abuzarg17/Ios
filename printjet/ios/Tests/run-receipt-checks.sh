#!/bin/sh
# Builds and runs the checks of Receipts with plain swiftc (no iOS SDK needed): amounts, what doesn't
# add up, editing, the AI's answer, the PDF's page, the Excel file (opened with openpyxl, if it is
# there) and which data follow which pages (Sources/PrintJet/Receipts, Files/LibraryStore.swift).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-receipt-checks"
made="$out-files"
s=Sources/PrintJet
rm -rf "$made"
mkdir -p "$made"
swiftc -swift-version 5 -o "$out" $s/Receipts/ReceiptAmounts.swift $s/Receipts/Receipt.swift $s/Receipts/ReceiptReader.swift $s/Receipts/ReceiptPages.swift $s/Receipts/ReceiptFiles.swift \
  $s/AI/JSON.swift $s/AI/Markdown.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift $s/Word/DocxWriter.swift $s/Word/ZipArchive.swift $s/Convert/ZipWriter.swift $s/Zip/ZipLock.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/ReceiptChecks/Answers.swift Tests/ReceiptChecks/main.swift $(sh Tests/ZipChecks/stand-in.sh)
"$out" "$made" "$@"
if python3 -c "import openpyxl" 2>/dev/null; then python3 Tests/ReceiptChecks/open.py "$made/receipts.xlsx"; else echo "Excel file: not opened, openpyxl isn't there"; fi
