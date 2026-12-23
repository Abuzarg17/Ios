#!/bin/sh
# Builds and runs the checks of Scan document with plain swiftc (no iOS SDK needed): what is in
# Sources/PrintJet/DocScan without UIKit, on pages drawn by the checks themselves.
# Names of parts as arguments run only those (-v: say more). DOCSCAN_SHOTS=<folder> keeps the
# pictures (.ppm), DOCSCAN_ALL=1 bends every kind of page in every way.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-docscan-checks"
p=Sources/PrintJet s=$p/DocScan
swiftc -O -j4 -swift-version 5 -o "$out" $p/Tools/Corners.swift \
  $s/ScanRaster.swift $s/ScanSight.swift $s/ScanFilters.swift $s/ScanCleanUp.swift $s/ScanPaperFinder.swift $s/ScanFlatten.swift $s/ScanSheet.swift \
  $s/ScanPageStore.swift $s/ScanCrop.swift $s/ScanPlan.swift \
  $p/Text/TextPage.swift $p/Text/TextTable.swift $p/Text/TextUnseen.swift $p/Text/TextBidi.swift $p/Text/PlainText.swift $p/Pdf/PdfRaw.swift $p/Pdf/PdfPlace.swift $p/Pdf/PdfPictures.swift $p/Pdf/PdfStamps.swift $p/Pdf/PdfBinder.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift \
  Tests/DocScanChecks/*.swift
if [ $# -gt 0 ]; then exec "$out" "$@"; fi
# The slow parts side by side.
ok=0 pids=
for part in "looks clean-up paper store habits crop pdf" bent bent-other flat; do
  "$out" $part & pids="$pids $!"
done
for pid in $pids; do wait "$pid" || ok=1; done
[ $ok = 0 ] && echo "Scan document: all parts passed" || echo "Scan document: FAILED"
exit $ok
