#!/bin/sh
# Builds and runs the checks of Count with plain swiftc (no iOS SDK, no network): things found on the phone
# in made-up photos (CountPhotos.swift), the AI's pieces with a stand-in for it, the marks with Undo and the
# page (Sources/PrintJet/Count). The four parts run side by side; the name of one runs only that.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-count-checks"
s=Sources/PrintJet
grep -q '^struct LibraryError' $s/Files/LibraryStore.swift
printf 'import Foundation\nstruct LibraryError: LocalizedError {\n    var errorDescription: String?\n    init(_ text: String) { errorDescription = text }\n}\n' > "$out-error.swift"
swiftc -O -swift-version 5 -o "$out" $s/Count/CountMark.swift $s/Count/CountFinder.swift $s/Count/CountAsk.swift $s/Count/CountDesk.swift $s/AI/JSON.swift $s/Tools/ZoomPlace.swift "$out-error.swift" \
  Tests/CountChecks/CountPhotos.swift Tests/CountChecks/main.swift
if [ -n "$1" ]; then exec "$out" "$1"; fi
pids= bad=0
for p in photos-1 photos-2 photos-3 rest; do "$out" $p > "$out-$p.log" 2>&1 & pids="$pids $!"; done
for p in $pids; do wait $p || bad=1; done
cat "$out"-photos-1.log "$out"-photos-2.log "$out"-photos-3.log "$out"-rest.log | awk '/ passed, .* failed$/ { p += $1; f += $3; n++; next } { print } END { print p+0 " passed, " f+0 " failed" (n < 4 ? "; a part broke off" : "") }'
exit $bad
