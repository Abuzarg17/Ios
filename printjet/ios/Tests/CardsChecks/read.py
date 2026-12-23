"""Draws made-up cards as JPEG files for the checks, and afterwards measures the PDFs with pypdf."""
import re
import sys
from pathlib import Path

folder = Path(sys.argv[2])
MM = 25.4 / 72


def pictures():
    from PIL import Image

    Image.new("RGB", (1002, 624), (20, 90, 160)).save(folder / "front.jpg")
    Image.new("L", (624, 1002), 128).save(folder / "back.jpg")


def pdf():
    from pypdf import PdfReader

    failed = passed = 0

    def check(what, ok):
        nonlocal failed, passed
        passed += ok
        failed += not ok
        if not ok:
            print("FAILED:", what)

    def near(what, got, want, by=0.05):
        check(f"{what}: got {got:.3f}, want {want:.3f}", abs(got - want) <= by)

    both = PdfReader(folder / "both.pdf", strict=True)
    page = both.pages[0]
    near("A4 is 210 mm wide", float(page.mediabox.width) * MM, 210.06)
    near("and 297 mm high", float(page.mediabox.height) * MM, 296.93)
    drawn = [[float(n) for n in m.split()] for m in re.findall(r"q ([-\d. ]+) cm /Im\d Do", page.get_contents().get_data().decode("latin-1"))]
    check("two pictures", len(drawn) == 2)
    front, back = drawn
    near("the front is 84.8 mm wide", front[0] * MM, 84.84)
    near("and 52.8 mm high", front[3] * MM, 52.83)
    near("the back stands upright", back[3] * MM, 84.84)
    near("62.6 mm from the edge", front[4] * MM, 62.61)
    near("the gap is 8 % of the page", (front[5] - back[5] - back[3]) * MM, 23.75)
    pictures = [i.image for i in page.images]
    check("300 dots an inch", [p.size for p in pictures] == [(1002, 624), (624, 1002)])
    check("in colour and in grey", [p.mode for p in pictures] == ["RGB", "L"])
    root = both.trailer["/Root"]
    check("other apps don't scale it", root["/ViewerPreferences"]["/PrintScaling"] == "/None")
    check("nor does PrintJet", bool(root["/PrintJetRealSize"]))
    check("and it says for how many pages", root["/PrintJetRealSizePages"] == len(both.pages))
    places = {}

    def visit(text, cm, tm, font, size):
        if text.strip():
            places[text.strip()] = (tm[4], tm[5])

    page.extract_text(visitor_text=visit)
    check(f"its text can be read: {sorted(places)}", sorted(places) == ["SAMPLE SARA", "UTOPIA"])
    if "SAMPLE SARA" in places:
        x, y = places["SAMPLE SARA"]
        near("the text lies over the words", x, front[4] + front[0] * 0.4, 0.5)
        check("in their height", front[5] + front[3] * 0.6 <= y <= front[5] + front[3] * 0.7)

    original = PdfReader(folder / "original.pdf", strict=True)
    check("a page for each side", len(original.pages) == 2)
    check("as large as the card", [[round(float(n), 2) for n in p.mediabox[2:]] for p in original.pages] == [[240.48, 149.76], [149.76, 240.48]])
    print(f"{passed} read by pypdf, {failed} failed")
    sys.exit(failed > 0)


{"pictures": pictures, "pdf": pdf}[sys.argv[1]]()
