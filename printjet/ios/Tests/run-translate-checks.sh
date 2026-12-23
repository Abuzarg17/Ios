#!/bin/sh
# Builds and runs the checks of Translate's logic with plain swiftc (no iOS SDK, no network; the AI is
# a stand-in): languages, cutting and joining, what is asked and kept, the files, and the model with a
# stand-in for the iPhone (Sources/PrintJet/Translate).
# Extra arguments go to the checks: "--files <folder>" writes the Word file, the text and the HTML of a PDF to look at.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-translate-checks"
s=Sources/PrintJet
t=$s/Translate
# Of what only the iPhone has, Tests/SpeakPhone.swift has as much as these two ask for.
{ echo "import Foundation"; grep -v "^import " $t/TranslateModel.swift; sed -n '/^struct ToolFile:/,/^}/p' $s/Tools/ToolFile.swift; } > "$out-model.swift"
swiftc -swift-version 5 -o "$out" $t/TranslateLanguages.swift $t/TranslatedText.swift $t/Translator.swift $t/TranslateDesk.swift $t/TranslateFiles.swift \
  $s/AI/JSON.swift $s/AI/Claude.swift $s/AI/Markdown.swift $s/Word/DocxWriter.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift \
  $s/Files/DocNames.swift $s/Tools/Tool.swift $s/AI/AskTask.swift $s/Remind/ScanDates.swift $s/PrintOrigin.swift "$out-model.swift" Tests/SpeakPhone.swift Tests/TranslateChecks/main.swift
"$out" "$@"
