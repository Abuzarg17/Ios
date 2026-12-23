#!/bin/sh
# Builds and runs the checks of the ZIP tool's logic with plain swiftc (no iOS SDK needed): packing, the
# passwords, unpacking ZIP, TAR and GZ, and hostile archives (Sources/PrintJet/Zip, Convert/ZipWriter.swift).
# Python makes the archives (ZipChecks/archives.py) and opens what was packed (ZipChecks/open.py), with
# `unzip` and `7z` beside it. On Linux it needs OpenSSL's and zlib's headers (ZipChecks/stand-in.sh).
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-zip-checks"
made="$out-files"
s=Sources/PrintJet
rm -rf "$made"
mkdir -p "$made"
swiftc -O -swift-version 5 -o "$out" $s/Zip/ZipLock.swift $s/Zip/UnpackStreams.swift $s/Zip/Unpacker.swift $s/Zip/Zipper.swift $s/Convert/ZipWriter.swift $s/Word/ZipArchive.swift \
  $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift Tests/ZipChecks/main.swift $(sh Tests/ZipChecks/stand-in.sh)
python3 -I Tests/ZipChecks/archives.py "$made" ../app/app/src/test/resources/archives
"$out" "$made"
python3 -I Tests/ZipChecks/open.py "$made"
