# PrintJet for iPhone

SwiftUI app with the same layout as the Android app: Home, Printers, Activity, Settings.

- Finds printers with Bonjour (`_ipp._tcp`, `_ipps._tcp`), the way iOS finds AirPrint printers, or by IP address.
- Prints photos (several at once) and PDFs, and a test page, with a preview of every sheet.
- Copies, colour or black & white, paper size, fit/fill for photos, two-sided, and page selection.
- Sends straight to the chosen printer with AirPrint (`UIPrintInteractionController.print(to:)`), no system dialog.
- Opens PDFs and pictures shared from Files, Mail and Safari ("Open in PrintJet").
- Word to PDF: a .docx from WhatsApp, Files or Mail is converted on the phone with its own pages
  (paper, margins, headers and footers, fonts with Word's widths), then printed, saved or shared
  (`Sources/PrintJet/Word/`; checks: `Tests/run-word-checks.sh`).
- Keeps printing after you leave the app, with the job on the Lock Screen and in the Dynamic Island
  (a Live Activity, `Widgets/` plus `Sources/PrintJet/LiveActivity/`). Two-sided by hand: "Print side 2"
  and "Skip" work from the Live Activity, even after iOS has closed PrintJet. Xcode builds only: xtool
  (`Package.swift`) builds the app without the extension.

## Install on an iPhone with xtool

Every push that changes `printjet/ios` builds an unsigned `PrintJet.ipa` on a GitHub macOS runner
(`.github/workflows/ios.yml`) and attaches it to the **ios-latest** release of this repo.

On a Windows PC, run these in WSL (Ubuntu):

1. Install xtool and usbmuxd, as in xtool's Linux guide:
   `sudo apt-get install usbmuxd`, then download the xtool AppImage from
   https://github.com/xtool-org/xtool/releases/latest and put it on your PATH.
2. Pass the iPhone's USB connection into WSL with usbipd-win (`usbipd attach --wsl --busid <id>`).
3. `xtool auth login` with your Apple ID (a free one works).
4. Download `PrintJet.ipa` from the ios-latest release and run `xtool install PrintJet.ipa`.
   xtool signs it with your Apple ID while installing.
5. On the iPhone: Settings → General → VPN & Device Management → trust your Apple ID, and turn on
   Developer Mode if asked. Open PrintJet and allow Local Network access.

To build it yourself instead: `xtool setup` (needs Xcode.xip from developer.apple.com), then `xtool dev`
in this folder builds and installs in one step.

With a free Apple ID the app stops opening after 7 days; run `xtool install` again to renew it.
