"""Opens the Excel file of the receipts' checks with another program (openpyxl)."""
import datetime, sys
from openpyxl import load_workbook

sheet = load_workbook(sys.argv[1]).active
rows = list(sheet.iter_rows(values_only=True))
assert len(rows) == 9 and rows[0][0] == "Date", rows[0]
assert rows[2][:6] == (datetime.datetime(2026, 3, 14), "CORNER PANTRY", "Oat milk", 2, 3.25, 6.5), rows[2]
assert round(sum(r[9] for r in rows[1:] if isinstance(r[9], (int, float))), 2) == 47.54
assert sheet["B9"].data_type == "s", "a shop's name must never be a formula"
print("Excel file: opened by openpyxl")
