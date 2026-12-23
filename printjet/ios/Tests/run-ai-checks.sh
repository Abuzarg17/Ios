#!/bin/sh
# Builds and runs the checks of the AI tools' logic with plain swiftc (no iOS SDK, no network): what
# is sent, how an answer is read, Markdown, suggestions and the chat history (Sources/PrintJet/AI).
# Extra arguments go to the checks: "--docx <file>" writes a Word file to look at.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-ai-checks"
a=Sources/PrintJet/AI
swiftc -swift-version 5 -o "$out" $a/JSON.swift $a/Claude.swift $a/AskTask.swift $a/Markdown.swift $a/ChatStore.swift \
  Sources/PrintJet/Word/DocxWriter.swift Tests/AIChecks/main.swift
"$out" "$@"
