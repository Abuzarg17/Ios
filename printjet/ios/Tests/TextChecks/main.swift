import Foundation

// Checks for reading the text of documents; run by Tests/run-text-checks.sh.

var passed = 0, failed = 0

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    if got == want { passed += 1 } else {
        failed += 1
        print("FAILED line \(line): \(what)\n  got  \(got)\n  want \(want)")
    }
}

let root = FileManager.default.temporaryDirectory.appendingPathComponent("text-checks-\(UUID().uuidString)", isDirectory: true)
try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: root) }

func file(_ name: String, _ data: Data) -> URL {
    let url = root.appendingPathComponent(name)
    try! data.write(to: url)
    return url
}

func zip(_ name: String, _ parts: [(String, String)]) -> URL { file(name, DocxWriter.zip(parts.map { ($0.0, Data($0.1.utf8)) })) }

let w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\""

// Word: paragraphs, tabs and line breaks, a table, what was deleted, fields, and a text box that is there twice.
let body = """
<w:p><w:r><w:t>Dear Ms Miller,</w:t></w:r></w:p><w:p/>
<w:p><w:r><w:t xml:space="preserve">see you </w:t></w:r><w:del><w:r><w:delText>on Monday</w:delText></w:r></w:del><w:ins><w:r><w:t>on Friday</w:t></w:r></w:ins><w:r><w:tab/><w:t>at 5</w:t><w:br/><w:t>Bring &lt;tea&gt; &amp; cake</w:t></w:r></w:p>
<w:tbl><w:tr><w:tc><w:p><w:r><w:t>Tea</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>2</w:t></w:r></w:p><w:p><w:r><w:t>cups</w:t></w:r></w:p></w:tc></w:tr><w:tr><w:tc><w:p><w:r><w:t>Cake</w:t></w:r></w:p></w:tc><w:tc><w:p/></w:tc></w:tr></w:tbl>
<w:p><w:r><w:instrText>PAGE</w:instrText></w:r><mc:AlternateContent><mc:Choice><w:p><w:r><w:t>Box</w:t></w:r></w:p></mc:Choice><mc:Fallback><w:p><w:r><w:t>Box</w:t></w:r></w:p></mc:Fallback></mc:AlternateContent></w:p>
"""
let letter = zip("Letter.docx", [("[Content_Types].xml", "<Types/>"), ("word/document.xml", "<?xml version=\"1.0\"?><w:document \(w)><w:body>\(body)</w:body></w:document>"),
                                 ("word/footnotes.xml", "<w:footnotes \(w)><w:footnote><w:p><w:r><w:t>With lemon.</w:t></w:r></w:p></w:footnote></w:footnotes>")])
same("Word", OfficeText.read(letter) ?? [], ["Dear Ms Miller,\n\nsee you on Friday\tat 5\nBring <tea> & cake\nTea\t2 cups\nCake\nBox\n\nWith lemon."])

// PowerPoint: the slides in the order of their numbers, not of their names.
let a = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""
func slide(_ words: String) -> String { "<p:sld \(a)><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>\(words)</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>" }
same("PowerPoint", OfficeText.read(zip("Talk.pptx", [("ppt/slides/slide10.xml", slide("ten")), ("ppt/slides/slide2.xml", slide("two")), ("ppt/slides/slide1.xml", slide("one")),
                                                     ("ppt/slides/_rels/slide1.xml.rels", "<Relationships/>"), ("ppt/slideLayouts/slideLayout1.xml", slide("layout"))])) ?? [], ["one", "two", "ten"])

// OpenDocument: spaces, tabs, a heading, a comment that isn't part of the text, and a table.
let odt = """
<office:document-content xmlns:office="o" xmlns:text="t" xmlns:table="b"><office:body><office:text><text:h>Plan</text:h>
<text:p>Two<text:s text:c="2"/>spaces<text:tab/>and <text:span>bold</text:span><office:annotation><text:p>a note</text:p></office:annotation></text:p>
<table:table><table:table-row><table:table-cell><text:p>A</text:p></table:table-cell><table:table-cell><text:p>B</text:p></table:table-cell></table:table-row></table:table>
</office:text></office:body></office:document-content>
"""
same("OpenDocument", OfficeText.read(zip("Plan.odt", [("content.xml", odt)])) ?? [], ["Plan\nTwo  spaces\tand bold\nA\tB"])

// What isn't a document.
same("no ZIP", OfficeText.read(file("Broken.docx", Data("hello".utf8))) == nil, true)
same("another ZIP", OfficeText.read(zip("Other.docx", [("a.txt", "a")])) == nil, true)
same("broken XML keeps what came before", OfficeText.plain(Data("<w:document \(w)><w:p><w:r><w:t>One</w:t></w:r></w:p><w:p><w:r><w:t>Two".utf8)), "One")

// Web pages.
same("web page", HtmlText.plain("""
<html><head><title>T</title><style>p { color: red }</style></head><body><script>var a = "<p>no</p>";</script>
<h1>Bread  &amp;
butter</h1><p>One<br>two &lt;three&gt;</p><!-- <p>gone</p> --><ul><li>a</li><li>b</li></ul><table><tr><td>1</td><td>2</td></tr></table>&amp;lt;</body></html>
"""), "Bread & butter\n\nOne\ntwo <three>\n\na\n\nb\n\n1\t2\n\n&lt;")

same("signs by name and number", HtmlText.plain("<p>Gr&uuml;&szlig;e &mdash; 5&nbsp;&euro; &#8211; &#xe9;t&eacute; &yuml; &frac12; &copy; &AElig;</p>"), "Grüße — 5\u{a0}€ – été ÿ ½ © Æ")
same("what isn't a sign stays", HtmlText.plain("<p>a &foo; b &#0; c & d; &amp;eacute;</p>"), "a &foo; b &#0; c & d; &eacute;")
same("lines of <pre>", HtmlText.plain("<p>One\ntwo</p><pre class=x>a = 1\n  b = 2\n</pre><p>end</p>"), "One two\n\na = 1\nb = 2\n\nend")

// Lines of a picture: side by side, a new line, a new paragraph, and a second column.
func line(_ text: String, _ x: Double, _ y: Double, _ width: Double = 0.3) -> OcrLine { OcrLine(text: text, box: CGRect(x: x, y: y, width: width, height: 0.02), sure: 1) }
same("lines of a picture", OcrLine.text([line("Total", 0.1, 0.1), line("61.40", 0.7, 0.101), line("Thank you", 0.1, 0.125), line("Come again", 0.1, 0.2), line("Next column", 0.6, 0.1)]),
     "Total\t61.40\nThank you\n\nCome again\n\nNext column")
same("no lines", OcrLine.text([]), "")

print("reading text: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
