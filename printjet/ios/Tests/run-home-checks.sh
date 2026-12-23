#!/bin/sh
# Builds and runs the checks of Home with plain swiftc (no iOS SDK needed): the pages saved and their levels,
# what is counted, the figures, the tips and the last tab, every tool in one group, and the advice about paper.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-home-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Eco/EcoLevels.swift $s/Eco/PaperAdvice.swift $s/Tips/HomeTips.swift $s/Tools/Tool.swift $s/AI/AskTask.swift \
  $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift $s/AI/JSON.swift $s/Remind/ScanDates.swift Tests/HomeChecks/main.swift
"$out" "$@"
