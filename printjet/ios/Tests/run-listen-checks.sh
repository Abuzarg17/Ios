#!/bin/sh
# Builds and runs the checks of Read aloud's logic with plain swiftc (no iOS SDK, no network, no
# voice): sentences, times, languages, voices and the player (Sources/PrintJet/Listen).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-listen-checks"
l=Sources/PrintJet/Listen
swiftc -swift-version 5 -o "$out" $l/ListenScript.swift $l/ListenLanguage.swift $l/ListenVoices.swift $l/ListenPlayer.swift $l/ListenSummary.swift \
  Sources/PrintJet/AI/Markdown.swift Sources/PrintJet/Word/DocxWriter.swift Tests/ListenChecks/main.swift
"$out" "$@"
