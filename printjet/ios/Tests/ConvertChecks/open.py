"""Opens what ConvertChecks/main.swift wrote with other programs' readers. Usage: open.py <folder>"""
import struct
import subprocess
import sys
import zipfile
from pathlib import Path

import docx
import openpyxl
import pptx
import pypdf

out = Path(sys.argv[1])
passed = failed = 0


def same(what, got, want):
    global passed, failed
    if got == want:
        passed += 1
    else:
        failed += 1
        print(f"FAILED {what}\n  got  {got!r}\n  want {want!r}")


# ZIP, also with more entries than its old form can count.
with zipfile.ZipFile(out / "files.zip") as z:
    same("ZIP is whole", z.testzip(), None)
    same("ZIP names", z.namelist(), ["Züge/Fahrplan 😀.txt", "big.bin", "stored.bin", "empty.txt", "Empty folder/"])
    same("ZIP date", z.infolist()[0].date_time, (2026, 12, 23, 14, 30, 8))
    same("ZIP without a date", z.infolist()[1].date_time, (1980, 1, 1, 0, 0, 0))
    same("ZIP rights", [oct(i.external_attr >> 16) for i in z.infolist()][-2:], ["0o100644", "0o40755"])
with zipfile.ZipFile(out / "many.zip") as z:
    same("many entries", [len(z.namelist()), z.read("65999.txt")], [66000, b"65999"])
end = (out / "many.zip").read_bytes()[-98:]
same("many entries are counted the Zip64 way", [end[:4], struct.unpack("<QQ", end[24:40]), end[56:60], end[-22:-18], struct.unpack("<H", end[-12:-10])], [b"PK\6\6", (66000, 66000), b"PK\6\7", b"PK\5\6", (0xFFFF,)])
same("unzip agrees", subprocess.run(["unzip", "-tq", out / "files.zip"], capture_output=True).returncode, 0)
same("unzip agrees on many", subprocess.run(["unzip", "-tq", out / "many.zip"], capture_output=True).returncode, 0)

# Word.
d = docx.Document(str(out / "report.docx"))
text = [(p.style.name, p.text) for p in d.paragraphs if p.text]
same("Word title", text[0], ("Heading 1", "Report of the meeting"))
same("Word one paragraph", [text[1][0], text[1][1][:12], text[1][1][-10:]], ["Normal", "The club met", "long time."])
same("Word heading", text[2], ("Heading 2", "Costs"))
same("Word list", [t for _, t in text[3:5]], ["•\tGlass for the window", "•\tTwelve chairs"])
same("Word next page", text[5][1], 'The next meeting is in <March> & "April".')
same("Word tables", [[[c.text for c in r.cells] for r in t.rows] for t in d.tables],
     [[["Item", "Number", "Price"], ["Window", "1", "1,250.00"], ["Chair", "12", "49.50"], ["Paint, white", "3", "8.25"]], [["מוצר", "כמות", "מחיר"], ["לחם", "3", "12.50"], ["חלב", "2", "6.90"]]])
same("Word bold head", d.tables[0].rows[0].cells[0].paragraphs[0].runs[0].bold, True)
same("Word table from the right", [t._tbl.tblPr.find(docx.oxml.ns.qn("w:bidiVisual")) is not None for t in d.tables], [False, True])
same("Word paper", [round(d.sections[0].page_width.pt), round(d.sections[0].page_height.pt)], [595, 842])
wide = docx.Document(str(out / "wide.docx")).sections[0]
same("Word wide paper", [wide.orientation, round(wide.page_width.pt)], [docx.enum.section.WD_ORIENT.LANDSCAPE, 792])

# Excel.
b = openpyxl.load_workbook(out / "report.xlsx")
same("Excel sheets", b.sheetnames, ["Sheet 1", "Sheet 2", "Sheet 3", "Sheet 4"])
s = b["Sheet 1"]
rows = [[c for c in r if c is not None] for r in s.iter_rows(values_only=True)]
same("Excel title", rows[0], ["Report of the meeting"])
same("Excel table", rows[-4:], [["Item", "Number", "Price"], ["Window", 1, 1250], ["Chair", 12, 49.5], ["Paint, white", 3, 8.25]])
last = s.max_row
same("Excel formats", [s.cell(last - 2, 3).number_format, s.cell(last - 1, 3).number_format, s.cell(last, 2).number_format], ["#,##0.00", "0.00", "0"])
same("Excel bold", [s.cell(last - 3, 1).font.b, s.cell(last, 1).font.b], [True, False])
same("Excel text", b["Sheet 2"]["A1"].value, 'The next meeting is in <March> & "April".')
same("Excel empty page", b["Sheet 3"].max_row, 1)
same("Excel from the right", [bool(b[n].sheet_view.rightToLeft) for n in b.sheetnames], [False, False, False, True])
same("Excel first column", [c.value for c in b["Sheet 4"]["A"]], ["מוצר", "לחם", "חלב"])
p = openpyxl.load_workbook(out / "prices.xlsx")["Sheet 1"]
same("Excel from texts", [[c.value for c in r] for r in p.iter_rows(max_col=2)], [["Our prices", None], ["Tea", 1234.5], ["Coffee", 0.125], ["Code", "007"]])
same("Excel money", p["B2"].number_format, '#,##0.00\\ "€"')
same("a sheet of a workbook on its own", [[s.title for s in openpyxl.load_workbook(out / f"book{i}.xlsx")] for i in (1, 2)], [["Paint & tools"], ["Garden"]])

# PowerPoint.
d = pptx.Presentation(str(out / "slides.pptx"))
same("slides", [len(d.slides), d.slide_width, d.slide_height], [2, 12192000, 6858000])
same("pictures", [(s.shapes[0].left, s.shapes[0].top, s.shapes[0].width, s.shapes[0].height, s.shapes[0].image.content_type) for s in d.slides],
     [(3670973, 0, 4850053, 6858000, "image/jpeg"), (4191000, 889000, 3810000, 5080000, "image/jpeg")])

# LibreOffice opens all of them and lays them out.
def as_pdf(name):
    to = out / "pdf" / name
    subprocess.run(["soffice", f"-env:UserInstallation=file://{out.resolve()}/office", "--headless", "--convert-to", "pdf", "--outdir", to, out / name], check=True, capture_output=True, timeout=400)
    return pypdf.PdfReader(next(to.glob("*.pdf")))


r = as_pdf("report.docx")
same("LibreOffice: a page for each page", len(r.pages), 4)
same("LibreOffice: its text", ["Report of the meeting" in r.pages[0].extract_text(), "The next meeting" in r.pages[1].extract_text(), r.pages[2].extract_text().strip()], [True, True, ""])
same("LibreOffice: a wide page", float(as_pdf("wide.docx").pages[0].mediabox.width) > 780, True)
t = as_pdf("prices.xlsx").pages[0].extract_text()
same("LibreOffice: numbers look as they did", ["1,234.50 €" in t or "1.234,50 €" in t, "12.5 %" in t or "12,5 %" in t, "007" in t], [True, True, True])
same("LibreOffice: a sheet for each page", "Paint, white" in as_pdf("report.xlsx").pages[0].extract_text(), True)
same("LibreOffice: a sheet of a workbook on its own", [as_pdf(f"book{i}.xlsx").pages[0].extract_text().split()[0] for i in (1, 2)], ["Paint,", "Roses"])
same("LibreOffice: two slides", len(as_pdf("slides.pptx").pages), 2)

print(f"{passed} passed, {failed} failed")
sys.exit(failed > 0)
