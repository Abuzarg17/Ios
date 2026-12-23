#!/bin/sh
# Builds and runs the address checks with plain swiftc: the order the printer status check asks
# a printer's addresses in, and what each row of "Addresses tried" says
# (Sources/PrintJet/PrinterAddresses.swift), and the names given to printers (PrinterNames.swift). No iOS SDK needed.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-address-checks"
swiftc -o "$out" Sources/PrintJet/Models.swift Sources/PrintJet/PrinterAddresses.swift Sources/PrintJet/PrinterNames.swift Tests/AddressChecks/main.swift
"$out"
