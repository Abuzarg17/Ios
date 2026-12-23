#!/bin/sh
# Builds and runs the checks of the reminders with plain swiftc (no iOS SDK needed): their times, which
# notifications wait after each change to My files, what they say, and what the AI may see and finds in new scans.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-remind-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift $s/AI/JSON.swift \
  $s/Remind/ReminderForm.swift $s/Remind/ReminderPlan.swift $s/Remind/ScanDates.swift Tests/RemindChecks/main.swift
"$out" "$@"
