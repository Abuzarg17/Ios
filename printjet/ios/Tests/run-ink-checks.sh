#!/bin/sh
# Builds and runs the ink checks with plain swiftc: friendly ink names, negative marker-levels,
# ink-tank printers and ink outlines (Sources/PrintJet/IPP/InkSupply.swift, IppPrinterInfo.swift),
# and the widget snapshot's unmeasured inks (HomeWidgets/PrinterSnapshot.swift).
# No iOS SDK needed.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-ink-checks"
swiftc -o "$out" Sources/PrintJet/Models.swift Sources/PrintJet/IPP/IppMessage.swift \
  Sources/PrintJet/IPP/IppPrinterInfo.swift Sources/PrintJet/IPP/InkSupply.swift \
  Sources/PrintJet/HomeWidgets/PrinterSnapshot.swift Tests/InkChecks/main.swift
"$out"
