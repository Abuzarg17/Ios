#!/bin/sh
# Builds and runs the checks of Translate's logic with plain swiftc (no iOS SDK, no network; the AI is
# a stand-in): languages, cutting and joining, what is asked and kept, the files (Sources/PrintJet/Translate).
# Extra arguments go to the checks: "--files <folder>" writes the Word file, the text and the HTML of a PDF to look at.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-translate-checks"
s=Sources/PrintJet
t=$s/Translate
swiftc -swift-version 5 -o "$out" $t/TranslateLanguages.swift $t/TranslatedText.swift $t/Translator.swift $t/TranslateDesk.swift $t/TranslateFiles.swift \
  $s/AI/JSON.swift $s/AI/Claude.swift $s/AI/Markdown.swift $s/Word/DocxWriter.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift Tests/TranslateChecks/main.swift
"$out" "$@"
