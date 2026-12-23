#!/bin/sh
# Builds and runs the checks of Read aloud's logic with plain swiftc (no iOS SDK, no network, no
# voice): sentences, times, languages, voices and the player, and the model with a stand-in for the
# iPhone (Sources/PrintJet/Listen).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-listen-checks"
s=Sources/PrintJet
l=$s/Listen
# Of what only the iPhone has, Tests/SpeakPhone.swift has as much as these two ask for.
{ echo "import Foundation"; grep -v "^import " $l/ListenModel.swift; sed -n '/^struct ToolFile:/,/^}/p' $s/Tools/ToolFile.swift; } > "$out-model.swift"
swiftc -swift-version 5 -o "$out" $l/ListenScript.swift $l/ListenLanguage.swift $l/ListenVoices.swift $l/ListenPlayer.swift $l/ListenSummary.swift \
  $s/AI/JSON.swift $s/AI/Claude.swift $s/AI/Markdown.swift $s/Word/DocxWriter.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift \
  $s/Files/DocNames.swift $s/Tools/Tool.swift $s/AI/AskTask.swift $s/Remind/ScanDates.swift "$out-model.swift" Tests/SpeakPhone.swift Tests/ListenChecks/main.swift
"$out" "$@"
