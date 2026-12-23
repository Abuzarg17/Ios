#!/bin/sh
# Builds and runs the checks of Edit PDF with plain swiftc (no iOS SDK needed): the objects, undo, and
# what is written into the PDF and taken out of it, also read by pdftotext and pdftoppm if they are
# installed. What draws needs an iPhone and is checked there. "--keep <folder>" leaves the PDFs it
# makes there, to be looked at with other programs.
set -e
cd "$(dirname "$0")/.."
out="${TMPDIR:-/tmp}/printjet-edit-checks"
s=Sources/PrintJet
swiftc -swift-version 5 -o "$out" $s/Edit/EditMarks.swift $s/Edit/EditOutlines.swift $s/Edit/EditLetters.swift $s/Edit/EditTemplates.swift $s/Edit/EditPrefs.swift $s/Edit/EditDesk.swift $s/Edit/EditTouch.swift $s/Edit/EditKept.swift $s/Edit/EditSmooth.swift $s/Edit/EditPdf.swift $s/RealSize.swift $s/Edit/EditPdfFont.swift $s/Edit/EditContent.swift $s/Edit/EditDemo.swift \
  $s/Tools/Argb.swift $s/Tools/Corners.swift $s/Tools/ZoomPlace.swift $s/Pdf/PdfRaw.swift $s/Pdf/PdfPlace.swift $s/Pdf/PdfBinder.swift $s/Pdf/PdfStamps.swift $s/Pdf/PdfPictures.swift $s/Files/Doc.swift $s/Files/LibraryStore.swift $s/Files/DocNames.swift \
  Tests/WordChecks/Inflate.swift Tests/PdfChecks/Deflate.swift Tests/EditChecks/Fonts.swift Tests/EditChecks/Pages.swift Tests/EditChecks/Content.swift Tests/EditChecks/main.swift
"$out" "$@"
