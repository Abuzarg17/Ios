#!/bin/sh
# Builds and runs the eSCL (scanning) checks with plain swiftc: capability and status parsing
# against HP samples in Tests/ScanChecks/samples, the ScanSettings builder, and the scanner
# certificate pins (Scan/ScanPins.swift). No iOS SDK needed.
# On a Mac it also builds the scanner client (Scan/ScannerClient.swift) and runs it against two
# HTTPS servers on this Mac's private address (openssl s_server, each with its own self-signed
# certificate), to check the pinning end to end. That part is skipped when the Mac has no private
# IPv4 address or no openssl, or the servers can't be reached.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-scan-checks"
sources="Sources/PrintJet/Scan/ESCL.swift Sources/PrintJet/Scan/ScanPins.swift"

if [ "$(uname)" != Darwin ]; then
  swiftc -o "$out" $sources Tests/ScanChecks/main.swift
  exec "$out" Tests/ScanChecks/samples
fi

swiftc -D SCAN_CLIENT -o "$out" $sources Sources/PrintJet/Scan/ScannerClient.swift Tests/ScanChecks/main.swift

# Pins are only kept for local addresses, so the servers must be reached at a private one.
ip=$(ifconfig 2>/dev/null | awk '/inet /{print $2}' | grep -E '^(10|192\.168|172\.(1[6-9]|2[0-9]|3[01]))\.' | head -1 || true)
if [ -n "$ip" ] && command -v openssl >/dev/null 2>&1; then
  work=$(mktemp -d)
  pids=""
  # wait answers 143 for a killed server; without || : set -e would make that the script's status.
  trap '{ kill $pids; wait $pids; } 2>/dev/null || :; rm -rf "$work"' EXIT
  mkdir -p "$work/www/eSCL"
  cp Tests/ScanChecks/samples/hp-smarttank-flatbed-capabilities.xml "$work/www/eSCL/ScannerCapabilities"
  for n in a b; do
    openssl req -x509 -newkey rsa:2048 -nodes -keyout "$work/$n.key" -out "$work/$n.crt" -days 2 \
      -subj "/CN=PrintJet test scanner $n" >/dev/null 2>&1 || true
  done
  # No TLS session resumption, so every connection shows its certificate.
  opts=""
  for o in -no_resume_ephemeral -no_cache -no_ticket; do
    if openssl s_server -help 2>&1 | grep -q -- " $o "; then opts="$opts $o"; fi
  done
  # Certificate a on 18443-18445, b on 18446 and 18447 (see checkClient in main.swift). -WWW
  # serves files from the current folder: GET /eSCL/ScannerCapabilities.
  for spec in 18443:a 18444:a 18445:a 18446:b 18447:b; do
    port=${spec%:*} n=${spec#*:}
    (cd "$work/www" && exec openssl s_server -quiet -WWW $opts -accept "$port" -cert "$work/$n.crt" -key "$work/$n.key") \
      >/dev/null 2>&1 &
    pids="$pids $!"
  done
  for i in 1 2 3 4 5 6 7 8 9 10; do
    if nc -z "$ip" 18443 2>/dev/null && nc -z "$ip" 18447 2>/dev/null; then break; fi
    sleep 0.5
  done
  export PJ_TLS_HOST="$ip" PJ_TLS_PORT=18443
fi
"$out" Tests/ScanChecks/samples
