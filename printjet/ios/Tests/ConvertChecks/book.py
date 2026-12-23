"""Makes a workbook as Excel has them, for ConvertBook to take apart. Usage: book.py <folder>"""
import sys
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
