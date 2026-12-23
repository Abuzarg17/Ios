import SwiftUI
import WidgetKit

/**
 Screenshot mode, `-PJScreen widgets`: the Printer widget in every size, drawn with the widget
 extension's own views (PrinterWidgetViews.swift) at iPhone 17 Pro Max sizes, on a plain backdrop
 like a Home Screen and a Lock Screen. App-only; the extension never compiles it.
 */
struct WidgetGallery: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ZStack {
            (scheme == .dark ? Color(white: 0.08) : Color(red: 0.86, green: 0.89, blue: 0.94))
                .ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    caption("Home Screen")
                    HStack(spacing: 22) {
                        tile(.sample, .systemSmall)
                        tile(.sampleStopped, .systemSmall)
                    }
                    tile(.samplePrinting, .systemMedium)
                    tile(.sampleNone, .systemSmall)

                    caption("Lock Screen")
                    VStack(alignment: .leading, spacing: 10) {
                        PrinterInlineView(snapshot: .samplePrinting)
                            .font(.subheadline.weight(.semibold))
                        HStack(spacing: 10) {
                            PrinterCircularView(snapshot: .sample).frame(width: 76, height: 76)
                            // AccessoryWidgetBackground draws only on the Lock Screen: a stand-in disc.
                            PrinterCircularView(snapshot: .sampleStopped).frame(width: 76, height: 76)
                                .background(Circle().fill(.white.opacity(0.16)))
                            PrinterRectangularView(snapshot: .samplePrinting).frame(width: 172, height: 76)
                        }
                    }
                    .foregroundStyle(.white)
                    .padding(14)
                    .background(Color(red: 0.12, green: 0.16, blue: 0.27), in: RoundedRectangle(cornerRadius: 22, style: .continuous))
                    .environment(\.colorScheme, .dark)
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 12)
            }
        }
    }

    private func caption(_ text: String) -> some View {
        Text(text.uppercased()).font(.caption.weight(.bold)).foregroundStyle(.secondary)
    }

    /// One Home Screen widget at its size, with the system's padding and corner.
    private func tile(_ snapshot: PrinterSnapshot, _ family: WidgetFamily) -> some View {
        let size = family == .systemMedium ? CGSize(width: 364, height: 170) : CGSize(width: 170, height: 170)
        return PrinterWidgetView(snapshot: snapshot, family: family)
            .padding(16)
            .frame(width: size.width, height: size.height)
            .background(Color(uiColor: .systemBackground), in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
    }
}
