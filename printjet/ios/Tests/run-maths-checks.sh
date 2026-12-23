#!/bin/sh
# Builds and runs the checks of Math with plain swiftc (no iOS SDK needed): LaTeX to MathML and to
# plain characters, the AI's answer and the page it stands on, and what is kept until the tool is left (Sources/PrintJet/Maths).
# "--pages <folder> Sources/PrintJet/Maths/Resources/STIXTwoMath-subset.ttf" writes pages to look at.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-maths-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Maths/MathsLatex.swift $s/Maths/MathsMl.swift $s/Maths/MathsSolution.swift $s/Maths/MathsKept.swift $s/AI/JSON.swift $s/Tools/Corners.swift \
  Tests/MathsChecks/Exercises.swift Tests/MathsChecks/main.swift
"$out" "$@"
