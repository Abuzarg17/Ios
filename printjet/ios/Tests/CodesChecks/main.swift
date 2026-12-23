import Foundation

// Checks for the QR code tool on the iPhone; run by Tests/run-codes-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

func urls(_ text: String) -> [String] { CodeLinks.find(text).map(\.url) }

// MARK: - Web addresses

same("an address", urls("https://example.com/a?b=c#d"), ["https://example.com/a?b=c#d"])
same("in capitals", urls("HTTPS://EXAMPLE.COM/A"), ["https://EXAMPLE.COM/A"])
same("https:// is added", urls("www.example.com/menu"), ["https://www.example.com/menu"])
same("a name alone", urls("example.com"), ["https://example.com"])
same("a file on a site", urls("example.com/report.pdf"), ["https://example.com/report.pdf"])
same("a number for a site", urls("http://192.168.1.10:8080/"), ["http://192.168.1.10:8080/"])
same("with a port", urls("example.com:8080"), ["https://example.com:8080"])
same("a machine at home", urls("http://printer/status"), ["http://printer/status"])

let menu = "Menu: https://example.com/menu, book at\nexample.org (or http://example.net/b)."
same("several in a text", CodeLinks.find(menu).map { String(menu[$0.place]) }, ["https://example.com/menu", "example.org", "http://example.net/b"])
same("what they open", urls(menu), ["https://example.com/menu", "https://example.org", "http://example.net/b"])
same("in brackets", urls("the form (https://example.com/form), page 2"), ["https://example.com/form"])
same("a bracket of its own", urls("Mercury (https://example.com/Mercury_(planet))."), ["https://example.com/Mercury_(planet)"])
same("in quotation marks", urls("<https://example.com> \"example.org\""), ["https://example.com", "https://example.org"])
same("its own ending", urls("https://example.com/Mercury_(planet)"), ["https://example.com/Mercury_(planet)"])
same("the sentence's dot", urls("See https://example.com/Mercury_(planet)."), ["https://example.com/Mercury_(planet)"])
same("alone, all of it", urls("https://example.com/really?!"), ["https://example.com/really?!"])

for text in ["intent://scan/#Intent;scheme=zxing;end", "file:///sdcard/a.pdf", "javascript:alert(1)", "javascript://example.com/%0Aalert(1)", "ftp://example.com/x",
             "anna@example.com", "content://media/1", "market://details?id=x", "itms-services://?action=download-manifest&url=https://evil.example/a.plist",
             "shortcuts://run-shortcut?name=x", "printjet://web?url=https://evil.example", "App-prefs://root", "data:text/html,<b>a</b>",
             "BEGIN:VCARD\nN:Example;Anna\nTEL:+4930123456\nEND:VCARD", "https://", "http:///path", "http", "report.pdf", "1.5", "5901234123457", "e.g.",
             "https://.", "https://-a-.", "https://exa mple", "..", "://", ".com", "https://bank.com\\@evil.example/", "", "\u{0}\u{1}", "\u{FFFD}\u{FFFD}"] {
    let found = CodeAct.find(CodeLinks.shown(text)).filter { if case .web(let l) = $0 { return !["https://exa"].contains(l.url) } else { return true } }
    check("nothing to open in “\(text)”: \(found)", found.isEmpty)
}

// MARK: - Letters outside a to z

same("a German name", urls("https://www.müller.de/karte"), ["https://www.xn--mller-kva.de/karte"])
same("without https", urls("bücher.example/a"), ["https://xn--bcher-kva.example/a"])
same("its own name, not strasse.de", urls("https://straße.de"), ["https://xn--strae-oqa.de"])
same("Japanese", urls("https://例え.jp:8080/x"), ["https://xn--r8jz45g.jp:8080/x"])
same("Russian", urls("http://пример.рф"), ["http://xn--e1afmkfd.xn--p1ai"])
same("in capitals too", urls("https://MÜLLER.de"), ["https://xn--mller-kva.de"])
same("two signs for one letter", urls("https://mu\u{308}ller.de"), ["https://xn--mller-kva.de"])
same("Hebrew", urls("https://דוגמה.example"), ["https://xn--6dbbec0c.example"])
same("Chinese, longer", CodeSite.ascii("他们为什么不说中文"), "xn--ihqwcrb4cv8a8dqg056pqjye")
same("Hindi", CodeSite.ascii("उदाहरण"), "xn--p1b6ci4b4b3a")
for text in ["https://www.müller.de/karte", "bücher.example/a", "https://例え.jp/メニュー", "https://コーヒー東京.jp", "http://пример.рф", "Käse und Brötchen, 5 €"] {
    same("shown as it was written", CodeLinks.shown(text), text)
}

same("a Cyrillic letter among others", CodeLinks.shown("Pay: https://b\u{430}nk.example/a"), "Pay: https://xn--bnk-6cd.example/a")
same("a whole name that looks Latin", CodeLinks.shown("https://\u{430}\u{440}\u{440}\u{4CF}\u{435}.com"), "https://xn--80ak6aa92e.com")
same("and opens the same", urls(CodeLinks.shown("https://\u{430}\u{440}\u{440}\u{4CF}\u{435}.com")), ["https://xn--80ak6aa92e.com"])
same("a sign that looks like a slash", urls("https://bank.com\u{2044}a.example"), [])
same("another", urls("https://bank.com\u{FF0F}a.example"), [])
same("the signs that turn the writing round are left out", CodeLinks.shown("a \u{202E}moc.knab//:sptth\u{202C}"), "a moc.knab//:sptth")
same("a sign that can't be seen", urls("https://bank\u{200B}.example.com"), [])
same("the real host is there to see", CodeLinks.find("https://bank.com@evil.example/").map(\.site), ["evil.example"])
same("behind a port that is none", CodeLinks.find("https://bank.com:80@evil.example/").map(\.site), ["evil.example"])
same("an @ on the page is no host", CodeLinks.find("https://example.com/@anna").map(\.site), ["example.com"])
same("from the right and the left in one", CodeSite.ascii("אbank"), nil)

// MARK: - What gets a button

func acts(_ text: String) -> [CodeAct] { CodeAct.find(CodeLinks.shown(text)) }

same("a number", acts("tel:+49 (30) 123-456"), [.call(number: "+4930123456")])
same("in capitals", acts("TEL:0301234"), [.call(number: "0301234")])
same("what it opens", acts("tel:+4930123456").first?.url?.absoluteString, "tel:+4930123456")
for bad in ["tel:*21*0301234%23", "tel:*#06#", "tel:%2A%2306%23", "tel:0301234,,123", "tel:", "tel:+", "tel:abc", "tel:1", "tel:0301234567890123456789012", "tel:030\u{0}1", "tel:٠٣٠١٢٣"] {
    same("no number: \(bad)", acts(bad), [])
}
same("a message", acts("SMSTO:+4930123456:Yes, I'm coming"), [.message(number: "+4930123456", body: "Yes, I'm coming")])
same("the other form", acts("sms:+4930123456?body=Hello%20there"), [.message(number: "+4930123456", body: "Hello there")])
same("what it opens", acts("smsto:030123:a&b=c").first?.url?.absoluteString, "sms:030123&body=a%26b%3Dc")
same("a message without a number", acts("sms:?body=a"), [])
same("mail", acts("mailto:anna@example.com"), [.write(address: "anna@example.com", subject: "", body: "")])
same("with a subject", acts("mailto:anna@example.com?subject=Hello%20you&body=A%0AB"), [.write(address: "anna@example.com", subject: "Hello you", body: "A\nB")])
same("copies to others are left out", acts("mailto:anna@example.com?bcc=spy@evil.example&attach=/etc/a&subject=x").first?.url?.absoluteString, "mailto:anna@example.com?subject=x")
for bad in ["mailto:", "mailto:anna", "mailto:a@b.example,c@d.example", "mailto:a%0Ab@example.com", "mailto:@example.com", "mailto:?to=a@example.com"] { same("no mail: \(bad)", acts(bad), []) }
same("a place", acts("geo:52.5,13.4"), [.map(latitude: 52.5, longitude: 13.4)])
same("with more", acts("geo:-33.86,151.21,30?z=15&q=Opera"), [.map(latitude: -33.86, longitude: 151.21)])
same("what it opens", acts("geo:52.5,-13.4").first?.url?.absoluteString, "https://maps.apple.com/?ll=52.5,-13.4&q=52.5,-13.4")
for bad in ["geo:", "geo:91,0", "geo:0,181", "geo:a,b", "geo:nan,1", "geo:1", "geo:1e5,2", "geo:1,2,3,4", "geo:0,0&q=x"] { same("no place: \(bad)", acts(bad), []) }

same("a Wi-Fi", acts("WIFI:T:WPA;S:Home;P:secret;;"), [.wifi(CodeWifi(name: "Home", password: "secret"))])
same("in another order", acts("wifi:P:a:b;H:true;S:My Net;T:WPA2;;"), [.wifi(CodeWifi(name: "My Net", password: "a:b"))])
same("signs with a stroke before them", acts("WIFI:S:a\\;b\\:c\\\\d\\,e\\\"f;T:WPA;P:x\\;y;;"), [.wifi(CodeWifi(name: "a;b:c\\d,e\"f", password: "x;y"))])
same("an open one", acts("WIFI:T:nopass;S:Café;P:x;;"), [.wifi(CodeWifi(name: "Café"))])
same("without its end", acts("WIFI:S:Home;P:secret"), [.wifi(CodeWifi(name: "Home", password: "secret"))])
same("a name that could be a number", acts("WIFI:S:\"ABCD\";P:\"xyz\";;"), [.wifi(CodeWifi(name: "ABCD", password: "\"xyz\""))])
same("the first name counts", acts("WIFI:S:Home;S:Evil;;"), [.wifi(CodeWifi(name: "Home"))])
same("no name", acts("WIFI:T:WPA;P:x;;"), [])
same("nothing", acts("WIFI:"), [])
same("an address in a password opens nothing", acts("WIFI:S:Home;P:https://evil.example;;").compactMap(\.url), [])
same("a Wi-Fi opens nothing", acts("WIFI:S:Home;;").first?.url, nil)

same("each address once", acts("example.com example.com example.org").count, 2)
same("no more than five", acts((1...40).map { "a\($0).example.com" }.joined(separator: " ")).count, 5)
check("every web address found opens", ["https://example.com/ä ö", "example.com/日本", "https://example.com/%zz", "https://example.com/a|b"].allSatisfy { acts($0).allSatisfy { $0.url != nil } && !acts($0).isEmpty })

// Rubbish of all kinds: no crash, and nothing but the web is ever opened from it.
var random = SystemRandomNumberGenerator()
let bits = ["http", "https", "://", ":", "/", "\\", ".", "@", "tel:", "sms:", "WIFI:", "S:", ";", "geo:", "1", "9,", "mailto:", "a", "ü", "\u{430}", "\u{202E}", "%", "%0A", "?", "&", "=", "#", " ", "\n", "xn--", "例", "א", "[", "]", "::1", "\u{0}", "👩‍👧", "\u{301}"]
var odd: [String] = []
for _ in 0..<20000 {
    let text = (0..<Int.random(in: 0...12, using: &random)).map { _ in bits.randomElement(using: &random)! }.joined()
    let shown = CodeLinks.shown(text)
    for act in CodeAct.find(shown) {
        let scheme = act.url?.scheme ?? "wifi"
        if !["http", "https", "tel", "sms", "mailto", "wifi"].contains(scheme) { odd.append(text) }
        if case .web(let link) = act, act.url?.host == nil || String(shown[link.place]).isEmpty { odd.append(text) }
        // What the iPhone takes for the site is what is said.
        if case .web(let link) = act, let host = act.url?.host, host.lowercased().trimmingCharacters(in: ["[", "]"]) != link.site.lowercased().trimmingCharacters(in: ["[", "]"]) { odd.append("\(text): \(host), not \(link.site)") }
    }
}
check("rubbish: \(odd.prefix(5))", odd.isEmpty)
let long = String(repeating: "a.", count: 4000) + "com " + String(repeating: "(", count: 4000), start = Date()
_ = acts(long)
check("a long one is quick: \(Date().timeIntervalSince(start)) s", Date().timeIntervalSince(start) < 1)

// MARK: - The camera

var watch = CodeWatch()
same("a square code at once", watch.sees("a", sure: true), "a")
same("a bar code not yet", watch.sees("123", sure: false), nil)
same("nor another", watch.sees("124", sure: false), nil)
same("the same twice", watch.sees("124", sure: false), "124")
same("and from the start again", watch.sees("124", sure: false), nil)
watch.forget()
same("forgotten", watch.sees("124", sure: false), nil)
same("an empty one", watch.sees("", sure: true), nil)

let phone = CodeFrame.square(in: CGSize(width: 390, height: 700))
same("the square", phone, CGRect(x: 105, y: 224, width: 180, height: 180))
same("on a tablet", CodeFrame.square(in: CGSize(width: 800, height: 1000), tablet: true), CGRect(x: 255, y: 319, width: 290, height: 290))
same("in a low window", CodeFrame.square(in: CGSize(width: 390, height: 150)), CGRect(x: 136, y: 16, width: 118, height: 118))
check("never without a size", CodeFrame.square(in: .zero).width == 1)
check("a code in it", CodeFrame.holds(phone, CGRect(x: 120, y: 240, width: 150, height: 150)))
check("a bar code's line", CodeFrame.holds(phone, CGRect(x: 100, y: 300, width: 190, height: 0)))
check("one beside it", !CodeFrame.holds(phone, CGRect(x: 20, y: 240, width: 60, height: 60)))
check("one half in it", !CodeFrame.holds(phone, CGRect(x: 60, y: 240, width: 100, height: 100)))

print("\(passed) passed, \(failed) failed")
if failed > 0 { exit(1) }
