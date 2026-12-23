#!/bin/sh
# Builds and runs the checks of the PDF tools with plain swiftc (no iOS SDK needed): splitting, names,
# passwords, and PrintJet's own reading and writing of PDF objects (Sources/PrintJet/Pdf). What needs
# PDFKit or pictures is checked in the simulator. Passwords are tried with other programs too, both ways, if Python
# has pikepdf, pypdf, cryptography and pypdfium2; on Linux OpenSSL's and zlib's headers are needed (ZipChecks/stand-in.sh).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-pdf-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Pdf/PdfRules.swift $s/Pdf/PdfRaw.swift $s/Pdf/PdfLock.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfBinder.swift $s/Pdf/PdfStamps.swift $s/Pdf/PdfPictures.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/PdfChecks/Hashes.swift Tests/PdfChecks/main.swift $(sh Tests/ZipChecks/stand-in.sh)
made="$out-files"
rm -rf "$made"
mkdir -p "$made"
if python3 -I -c "import pikepdf, pypdf, cryptography, pypdfium2" 2>/dev/null; then
  python3 -I Tests/PdfChecks/locks.py make "$made"
  "$out" "$made"
  python3 -I Tests/PdfChecks/locks.py open "$made"
else
  echo "Not checked: passwords with other programs (no pikepdf, pypdf, cryptography or pypdfium2)"
  "$out"
fi
