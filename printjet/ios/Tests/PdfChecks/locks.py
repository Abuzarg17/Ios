"""PDFs with a password from and for programs that aren't ours, for Tests/run-pdf-checks.sh.

"make <folder>" locks one PDF with qpdf (pikepdf) in every way there is; "open <folder>" opens what PrintJet locked with
qpdf, pypdf and PDFium. Needs pikepdf, pypdf with cryptography, and pypdfium2.
"""
import sys
from pathlib import Path

import pikepdf
import pypdf
import pypdfium2

folder = Path(sys.argv[2])
TITLE = "\u00dcber (alles) \u6f22\u5b57"


def make():
    pdf = pikepdf.new()
    font = pdf.make_indirect(pikepdf.Dictionary(Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type1, BaseFont=pikepdf.Name.Helvetica))
    for word in ("first", "second"):
        pdf.add_blank_page(page_size=(300, 300))
        page = pdf.pages[-1]
        page.Resources = pikepdf.Dictionary(Font=pikepdf.Dictionary(F=font))
        page.Contents = pdf.make_stream(b"%PrintJet begin\nBT /F 20 Tf 30 150 Td (" + word.encode() + b") Tj ET\n%PrintJet end\n")
    with pdf.open_metadata(set_pikepdf_as_editor=False) as about:
        about["dc:title"] = "made up"
    pdf.docinfo["/Title"] = TITLE
    pdf.attachments["note.txt"] = pikepdf.AttachedFileSpec(pdf, b"made-up contents", filename="note.txt")
    pdf.save(folder / "plain.pdf")
    packed = pikepdf.ObjectStreamMode.generate
    loose = pikepdf.ObjectStreamMode.disable
    for name, r, aes, about, mode in [
        ("r2", 2, False, False, loose), ("r3", 3, False, False, loose), ("r3-packed", 3, False, False, packed), ("r4-rc4", 4, False, False, loose),
        ("r4", 4, True, True, loose), ("r4-packed", 4, True, True, packed), ("r4-about", 4, True, False, loose), ("r5", 5, True, True, packed),
        ("r6", 6, True, True, loose), ("r6-packed", 6, True, True, packed), ("r6-about", 6, True, False, packed),
    ]:
        pdf.save(folder / f"their-{name}.pdf", object_stream_mode=mode, encryption=pikepdf.Encryption(user="user", owner="owner", R=r, aes=aes, metadata=about))
    for r in (3, 4, 6):
        pdf.save(folder / f"their-r{r}-accents.pdf", encryption=pikepdf.Encryption(user="\u00fcser", owner="\u00f6wner", R=r, aes=r > 3, metadata=r > 3))
    pdf.save(folder / "rights.pdf", encryption=pikepdf.Encryption(user="", owner="owner", R=6, allow=pikepdf.Permissions(modify_other=False)))


def open_all():
    for name, word in (("abc", "s3cret !"), ("accents", "\u00fc\u6f22\u5b57"), ("long", "x" * 127)):
        file = folder / f"our-{name}.pdf"
        pdf = pikepdf.open(file, password=word)
        assert (pdf.encryption.R, pdf.encryption.V, pdf.encryption.stream_method.name) == (6, 5, "aesv3"), pdf.encryption
        assert not pdf.check_pdf_syntax(), pdf.check_pdf_syntax()
        assert pdf.allow.modify_other and pdf.allow.print_highres and pdf.allow.extract
        assert str(pdf.docinfo["/Title"]) == TITLE
        assert pdf.attachments["note.txt"].get_file().read_bytes() == b"made-up contents"
        assert b"%PrintJet begin" in pdf.pages[0].Contents.read_bytes()
        assert len(pdf.trailer.ID) == 2
        r = pypdf.PdfReader(file)
        assert r.decrypt(word) and [p.extract_text().strip() for p in r.pages] == ["first", "second"] and r.metadata.title == TITLE
        d = pypdfium2.PdfDocument(file, password=word)
        assert [p.get_textpage().get_text_range() for p in d] == ["first", "second"]
        for wrong in ("", "other"):
            for opened in (lambda: pikepdf.open(file, password=wrong), lambda: pypdfium2.PdfDocument(file, password=wrong)):
                try:
                    opened()
                except (pikepdf.PasswordError, pypdfium2.PdfiumError):
                    continue
                raise AssertionError(f"{file.name} opens with {wrong!r}")
    print("qpdf, pypdf and PDFium open what PrintJet locked")


make() if sys.argv[1] == "make" else open_all()
