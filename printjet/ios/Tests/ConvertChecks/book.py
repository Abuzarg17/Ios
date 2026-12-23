"""Makes a workbook as Excel has them, for ConvertBook to take apart. Usage: book.py <folder>"""
import sys
import zipfile
from pathlib import Path

import openpyxl
from openpyxl.workbook.defined_name import DefinedName

b = openpyxl.Workbook()
b.active.title = "Paint & tools"
b.active.append(["Paint, white", 8.25])
hidden = b.create_sheet("Notes")
hidden["A1"] = "Nobody shall see this"
hidden.sheet_state = "hidden"
last = b.create_sheet("Garden")
last.append(["Roses", 12, "=B1*'Paint & tools'!B1"])
b.defined_names["Total"] = DefinedName("Total", attr_text="Notes!$A$1")
b.active = 2
b.save(Path(sys.argv[1]) / "book.xlsx")

# The same with another name for its main part, as some programs write it.
with zipfile.ZipFile(Path(sys.argv[1]) / "book.xlsx") as of, zipfile.ZipFile(Path(sys.argv[1]) / "strange.xlsx", "w") as to:
    for name in of.namelist():
        data = of.read(name)
        if name in ("[Content_Types].xml", "_rels/.rels"):
            data = data.replace(b"xl/workbook.xml", b"xl/book2.xml")
        to.writestr(name.replace("xl/workbook.xml", "xl/book2.xml").replace("xl/_rels/workbook.xml.rels", "xl/_rels/book2.xml.rels"), data)
