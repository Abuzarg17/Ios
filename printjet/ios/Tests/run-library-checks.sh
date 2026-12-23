#!/bin/sh
# Builds and runs the checks of My files with plain swiftc (no iOS SDK needed): documents, folders,
# the bin, sorting, filters and names (Sources/PrintJet/Files/Doc.swift, LibraryStore.swift, DocNames.swift, FilesRules.swift).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-library-checks"
f=Sources/PrintJet/Files
swiftc -swift-version 5 -o "$out" $f/Doc.swift $f/LibraryStore.swift $f/DocNames.swift $f/FilesRules.swift Tests/LibraryChecks/main.swift
"$out" "$@"
