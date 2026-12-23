#!/bin/sh
# Builds and runs the checks of one document's way through the tools with plain swiftc (no iOS SDK needed):
# scan, Get text, Edit, Sign, Pages, Convert, private and not, replaced and saved as new
# (Sources/PrintJet/Files/DocHandover.swift). The screens' own part (Tools/ToolFrame.swift) needs the iPhone.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-handover-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift $s/Files/DocHandover.swift $s/AI/JSON.swift \
  $s/Text/TextPage.swift $s/Text/TextTable.swift $s/Remind/ScanDates.swift Tests/HandoverChecks/main.swift
"$out" "$@"
