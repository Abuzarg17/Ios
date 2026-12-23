import SwiftUI
import PhotosUI
import ImageIO
import UIKit

/// The passport maker's state, as SnapForge keeps it in 01-block.js: the photo and its cut-out,
/// the frame's fit, the size and background colour, the found face, the lighting.
@MainActor
final class PassportEditor: ObservableObject {
    @Published private(set) var original: PassportImage?
    @Published private(set) var cutout: PassportImage?
    @Published private(set) var removed = false
    /// The cut-out came from the person model, not the flood fill (no Edge sensitivity then).
    @Published private(set) var aiUsed = false
    /// What the frame shows: the original or the cut-out, with the lighting.
    @Published private(set) var shown: UIImage?
    @Published private(set) var preset = PassportPreset.all[0]
    @Published private(set) var color = PassportColor.all[0]
    @Published var fit = PhotoFit(scale: 1, offX: 0, offY: 0) { didSet { refresh() } }
    @Published private(set) var face: FaceMarks?
    @Published var lighting = Lighting() { didSet { if lighting != oldValue { relight(after: 120) } } }
    @Published var tolerance: Double = Double(FloodFill.defaultTolerance) { didSet { toleranceChanged() } }
    @Published var showGuides = true
    @Published private(set) var busy: String?
    @Published var toast: String?
    @Published private(set) var fileName = "photo"
    @Published private(set) var checks: [CheckRow] = []
    @Published private(set) var sheetPreview: UIImage?
    /// Counts Auto-fit successes, for the success haptic.
    @Published private(set) var autoFits = 0

    private var lightTask: Task<Void, Never>?
    private var checkTask: Task<Void, Never>?
    private var sheetTask: Task<Void, Never>?
    private var toleranceTask: Task<Void, Never>?
    private var toastTask: Task<Void, Never>?

    var frame: CGSize { preset.frame }
    var hasPhoto: Bool { original != nil }
    var plan: SheetPlan { SheetPlan.best(cell: preset.cell) }
    var zoomRange: ClosedRange<CGFloat> {
        guard let original else { return 0.1...1 }
        return PhotoFit.zoomRange(image: original.size, frame: frame)
    }
    private var base: PassportImage? { removed ? cutout : original }

    // MARK: - Photo

    func load(_ image: UIImage, name: String) async {
        busy = "Loading…"
        let prepared = await Task.detached(priority: .userInitiated) { PassportEngine.prepare(image) }.value
        busy = nil
        guard let prepared else { say("Could not load that image"); return }
        start(with: prepared, name: name)
    }

    private func start(with photo: PassportImage, name: String) {
        original = photo
        cutout = nil
        removed = false
        aiUsed = false
        face = nil
        lightTask?.cancel()
        lighting = Lighting()
        lightTask?.cancel()
        shown = photo.image
        fileName = name
        fit = PhotoFit.initial(image: photo.size, frame: frame)
    }

    /// Screenshot mode: the sample portrait, face found and fitted.
    func loadDemo(_ image: UIImage, face marks: FaceMarks) {
        guard let photo = PassportEngine.prepare(image) else { return }
        let k = CGFloat(photo.width) / (image.size.width * image.scale)
        start(with: photo, name: "portrait.jpg")
        face = FaceMarks(eyeX: marks.eyeX * k, eyeY: marks.eyeY * k, rY: marks.rY * k, lY: marks.lY * k, chinY: marks.chinY * k)
        fit = PhotoFit.autoFit(face: face!, preset: preset, image: photo.size, frame: frame)
    }

    /// Start over, or the ✕ on the file chip.
    func clear() {
        original = nil
        cutout = nil
        removed = false
        aiUsed = false
        face = nil
        shown = nil
        checks = []
        sheetPreview = nil
        lightTask?.cancel()
        lighting = Lighting()
        lightTask?.cancel()
    }

    // MARK: - Fit

    /// "Auto-fit face".
    func autoFit() async {
        guard let original else { return }
        busy = "Finding the face…"
        let found = await Task.detached(priority: .userInitiated) { PassportEngine.findFace(in: original) }.value
        busy = nil
        guard let found else { say("Couldn’t find a face — position it by hand"); return }
        face = found
        fit = PhotoFit.autoFit(face: found, preset: preset, image: original.size, frame: frame)
        autoFits += 1
        say("Auto-fitted to the guides ✓")
    }

    /// The zoom slider: zooms about the middle of the frame.
    func zoom(to s: CGFloat) {
        fit = fit.zoomed(to: s, about: CGPoint(x: frame.width / 2, y: frame.height / 2))
    }

    func setPreset(_ p: PassportPreset) {
        preset = p
        if let original { fit = PhotoFit.initial(image: original.size, frame: frame) } else { refresh() }
    }

    func setColor(_ c: PassportColor) {
        color = c
        refresh()
    }

    // MARK: - Background

    /// "Remove background", and "Restore original" once removed.
    func toggleBackground() async {
        guard let original else { return }
        if removed {
            removed = false
            relight()
            return
        }
        if cutout != nil {
            removed = true
            relight()
            return
        }
        busy = "Removing background — AI…"
        let cut = await Task.detached(priority: .userInitiated) { PassportEngine.removeBackgroundAI(original) }.value
        busy = nil
        if let cut {
            aiUsed = true
            cutout = cut
            removed = true
            relight()
        } else {
            await floodFill()
        }
    }

    private func floodFill() async {
        guard let original else { return }
        busy = "Removing background…"
        let tol = Int(tolerance.rounded())
        let cut = await Task.detached(priority: .userInitiated) { PassportEngine.removeBackgroundFlood(original, tolerance: tol) }.value
        busy = nil
        guard let cut else { say("Could not remove background"); return }
        aiUsed = false
        cutout = cut
        removed = true
        relight()
    }

    private func toleranceChanged() {
        guard removed, !aiUsed else { return }
        toleranceTask?.cancel()
        toleranceTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(140))
            guard !Task.isCancelled else { return }
            await self?.floodFill()
        }
    }

    // MARK: - Lighting

    /// Shows the original or the cut-out with the current lighting.
    func relight(after ms: Int = 0) {
        lightTask?.cancel()
        lightTask = Task { @MainActor [weak self] in
            if ms > 0 { try? await Task.sleep(for: .milliseconds(ms)) }
            guard !Task.isCancelled, let self, let base = self.base else { return }
            let lighting = self.lighting
            let out = await Task.detached(priority: .userInitiated) { PassportEngine.lit(base, lighting) }.value
            guard !Task.isCancelled else { return }
            self.shown = out.image
            self.refresh()
        }
    }

    // MARK: - Check and sheet preview

    /// Runs the photo check (after 160 ms) and redraws the sheet preview (after 150 ms) once the
    /// photo stops changing.
    func refresh() {
        guard let shown else { return }
        let fit = fit, frame = frame, color = color, preset = preset, face = face, removed = removed
        checkTask?.cancel()
        checkTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(160))
            guard !Task.isCancelled else { return }
            let stats = await Task.detached(priority: .utility) { PassportEngine.stats(shown, fit: fit, frame: frame, color: color, face: face) }.value
            guard !Task.isCancelled else { return }
            self?.checks = PhotoCheck.rows(face: face, fit: fit, preset: preset, frame: frame, removed: removed, stats: stats)
        }
        sheetTask?.cancel()
        sheetTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(150))
            guard !Task.isCancelled else { return }
            let sheet = await Task.detached(priority: .utility) { () -> UIImage in
                let cell = preset.cell
                let photo = PassportEngine.composite(shown, fit: fit, frame: frame, color: color, size: cell)
                return PassportEngine.printSheet(photo: photo, cell: cell).image
            }.value
            guard !Task.isCancelled else { return }
            self?.sheetPreview = sheet
        }
    }

    // MARK: - Output

    /// The frame at [size] pixels.
    func photo(size: CGSize) -> UIImage? {
        guard let shown else { return nil }
        return PassportEngine.composite(shown, fit: fit, frame: frame, color: color, size: size)
    }

    func printSheet() -> (image: UIImage, plan: SheetPlan)? {
        guard let photo = photo(size: preset.cell) else { return nil }
        return PassportEngine.printSheet(photo: photo, cell: preset.cell)
    }

    func cutMarksSheet() -> UIImage? {
        guard let photo = photo(size: preset.cell) else { return nil }
        return PassportEngine.cutMarksSheet(photo: photo, cell: preset.cell)
    }

    func say(_ message: String) {
        toast = message
        toastTask?.cancel()
        toastTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(3))
            guard !Task.isCancelled else { return }
            self?.toast = nil
        }
    }
}

/// SnapForge's Passport Photo Maker in PrintJet, step by step as on the website, plus printing
/// the sheet straight to the printer.
struct PassportView: View {
    @EnvironmentObject private var state: AppState
    @StateObject private var editor = PassportEditor()
    @State private var pick: [PhotosPickerItem] = []
    @State private var camera = false
    @State private var sharing: SharedFile?

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(spacing: 16) {
                    toolHead
                    if editor.hasPhoto {
                        stage
                        controls
                    } else {
                        controls
                        emptyStage
                    }
                }
                .padding(16)
            }
            // Screenshot mode: the steps and the check, or the sheet and the downloads. Scrolled
            // once the check and the sheet preview have been drawn, as they change the height.
            .onChange(of: editor.sheetPreview != nil && !editor.checks.isEmpty) { _, ready in
                guard ready, let target = ["passport-controls": "steps", "passport-downloads": "downloads"][DemoMode.screen ?? ""] else { return }
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { proxy.scrollTo(target, anchor: .top) }
            }
        }
        .background(Color.page)
        .navigationTitle("Passport photo")
        .navigationBarTitleDisplayMode(.inline)
        // Auto-fit found the face; the background came off; a size or colour was picked.
        .sensoryFeedback(.success, trigger: editor.autoFits)
        .sensoryFeedback(.success, trigger: editor.removed) { _, removed in removed }
        .sensoryFeedback(.selection, trigger: editor.preset)
        .sensoryFeedback(.selection, trigger: editor.color)
        .overlay {
            if let busy = editor.busy {
                VStack(spacing: 12) {
                    ProgressView().controlSize(.large)
                    Text(busy).font(.subheadline)
                }
                .padding(24)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
            }
        }
        .overlay(alignment: .bottom) {
            if let toast = editor.toast {
                Text(toast)
                    .font(.subheadline)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 16).padding(.vertical, 11)
                    .background(.regularMaterial, in: Capsule())
                    .padding(.horizontal, 20).padding(.bottom, 12)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .onTapGesture { editor.toast = nil }
            }
        }
        .animation(.easeOut(duration: 0.2), value: editor.toast)
        .onChange(of: pick) { _, items in
            guard let item = items.first else { return }
            Task {
                // Decoded at twice the 1600 px the maker works at, not the camera's full 48 MP.
                if let image = await PhotoImport.image(item, maxPixel: 3200) {
                    await editor.load(image, name: Self.name(for: item))
                } else {
                    editor.say("Choose a photo (JPG, PNG, WebP or HEIC)")
                }
                pick = []
            }
        }
        // The guided camera (Camera/); its photo comes straight in and is fitted to the guides.
        .fullScreenCover(isPresented: $camera) {
            PassportCameraView(preset: editor.preset) { image in
                Task {
                    await editor.load(image, name: "camera-photo.jpg")
                    await editor.autoFit()
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: Self.cameraRequest)) { _ in openRequestedCamera(after: 0.1) }
        .sheet(item: $sharing) { file in
            ShareSheet(items: [file.url]) { completed in
                if completed, let done = file.done { editor.say(done) }
            }
        }
        .onAppear {
            if DemoMode.screen?.hasPrefix("passport-") == true, !editor.hasPhoto {
                editor.loadDemo(DemoMode.photo(.portrait), face: DemoMode.portraitFace)
            }
            // After the push to this screen has finished.
            openRequestedCamera(after: 0.6)
            if DemoMode.screen == "passport-camera" {
                // After the push to this screen has finished.
                DispatchQueue.main.asyncAfter(deadline: .now() + 1) { camera = true }
            }
        }
    }

    /// The "Make a passport photo" shortcut: open the guided camera when this screen shows (or
    /// now, if it already does).
    @MainActor private static var cameraRequested = false
    private static let cameraRequest = Notification.Name("PrintJetPassportCameraRequest")

    @MainActor static func requestCamera() {
        guard PassportCameraModel.hasCamera else { return }
        cameraRequested = true
        NotificationCenter.default.post(name: cameraRequest, object: nil)
    }

    private func openRequestedCamera(after delay: Double) {
        guard Self.cameraRequested else { return }
        Self.cameraRequested = false
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { camera = true }
    }

    private static func name(for item: PhotosPickerItem) -> String {
        let ext = item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"
        return "photo.\(ext)"
    }

    // MARK: - Head

    private var toolHead: some View {
        HStack(alignment: .top, spacing: 14) {
            IconBadge(symbol: "person.crop.square", size: 48)
            VStack(alignment: .leading, spacing: 4) {
                Text("Passport Photo Maker").font(.title2.weight(.bold))
                Text("Auto-fit the face, check the photo, remove the background and print a 300 DPI sheet.")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
    }

    // MARK: - Editor

    private var stage: some View {
        Card {
            VStack(spacing: 14) {
                PhotoFrame(editor: editor)
                    .frame(maxHeight: 460)
                HStack(spacing: 12) {
                    Image(systemName: "minus.magnifyingglass").foregroundStyle(.secondary)
                    Slider(value: Binding(get: { editor.fit.scale }, set: { editor.zoom(to: $0) }), in: editor.zoomRange)
                        .accessibilityLabel("Zoom")
                    Image(systemName: "plus.magnifyingglass").foregroundStyle(.secondary)
                }
                Label("Drag to reposition · pinch or slider to zoom · keep eyes near the green line", systemImage: "hand.draw")
                    .font(.caption).foregroundStyle(.secondary).multilineTextAlignment(.center)
                Toggle("Show positioning guides", isOn: $editor.showGuides)
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            .padding(16)
        }
    }

    private var emptyStage: some View {
        Card {
            VStack(spacing: 10) {
                IconBadge(symbol: "person.crop.rectangle", size: 56)
                Text("Your editor will appear here").font(.headline)
                Text("Upload a photo and tap Auto-fit face. Then download a 4×6 in print sheet with cut lines, or a single photo for an online form.")
                    .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            .padding(24)
            .frame(maxWidth: .infinity)
        }
    }

    // MARK: - Controls

    private var controls: some View {
        Card {
            VStack(alignment: .leading, spacing: 14) {
                StepLabel(text: "1 · Upload photo").id("steps")
                PhotosPicker(selection: $pick, maxSelectionCount: 1, matching: .images, preferredItemEncoding: .current) {
                    VStack(spacing: 6) {
                        Image(systemName: "square.and.arrow.up").font(.title2).foregroundStyle(Color.brand)
                        Text("Tap to upload").font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                        Text("Best results: a plain wall behind the subject").font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 24)
                    .background(RoundedRectangle(cornerRadius: 14).strokeBorder(Color.secondary.opacity(0.4), style: StrokeStyle(lineWidth: 1.5, dash: [6, 4])))
                }
                .accessibilityLabel("Choose a photo")
                if editor.hasPhoto {
                    HStack(spacing: 10) {
                        Image(systemName: "photo")
                        Text(editor.fileName).lineLimit(1).truncationMode(.middle)
                        Spacer()
                        Button { editor.clear() } label: { Image(systemName: "xmark").frame(width: 44, height: 44) }
                            .accessibilityLabel("Remove photo")
                    }
                    .font(.subheadline)
                    .padding(.leading, 12)
                    .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 11))
                }
                if PassportCameraModel.hasCamera {
                    wide("Take a photo with guides", "camera", style: .ghost) { camera = true }
                }
                if editor.hasPhoto {
                    wide("Auto-fit face", "wand.and.stars", style: .accent) { Task { await editor.autoFit() } }
                }

                StepLabel(text: "2 · Photo size")
                VStack(alignment: .leading, spacing: 6) {
                    Menu {
                        ForEach(PassportPreset.all) { p in
                            Button { editor.setPreset(p) } label: {
                                if p == editor.preset { Label(p.label, systemImage: "checkmark") } else { Text(p.label) }
                            }
                        }
                    } label: {
                        HStack {
                            Text(editor.preset.label).multilineTextAlignment(.leading).foregroundStyle(.primary)
                            Spacer()
                            Image(systemName: "chevron.up.chevron.down").font(.footnote).foregroundStyle(.secondary)
                        }
                        .font(.subheadline)
                        .padding(12)
                        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 11))
                    }
                    .accessibilityLabel("Photo size preset")
                    Text(editor.preset.dims).font(.caption).foregroundStyle(.secondary)
                }

                StepLabel(text: "3 · Background colour")
                HStack(spacing: 10) {
                    ForEach(PassportColor.all) { c in
                        let rgb = c.rgb
                        Button { editor.setColor(c) } label: {
                            RoundedRectangle(cornerRadius: 9)
                                .fill(Color(red: rgb.r, green: rgb.g, blue: rgb.b))
                                .frame(width: 40, height: 40)
                                .overlay(RoundedRectangle(cornerRadius: 9).strokeBorder(Color.secondary.opacity(0.3), lineWidth: 1))
                                .overlay(RoundedRectangle(cornerRadius: 11).stroke(editor.color == c ? Color.brand : .clear, lineWidth: 2.5).padding(-3))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(c.name)
                        .accessibilityAddTraits(editor.color == c ? .isSelected : [])
                    }
                }
                wide(editor.removed ? "↺ Restore original" : "Remove background", editor.removed ? nil : "scissors", style: .accent) {
                    Task { await editor.toggleBackground() }
                }
                .disabled(!editor.hasPhoto)
                if editor.removed && !editor.aiUsed {
                    HStack(spacing: 10) {
                        Text("Edge sensitivity").font(.subheadline).foregroundStyle(.secondary)
                        Slider(value: $editor.tolerance, in: 15...160, step: 1).accessibilityLabel("Background removal tolerance")
                    }
                    .padding(12)
                    .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 11))
                }

                if editor.hasPhoto {
                    photoCheck
                    lightingPanel
                }

                Divider().padding(.vertical, 4).id("downloads")

                if editor.hasPhoto, let preview = editor.sheetPreview {
                    StepLabel(text: "Print sheet preview")
                    VStack(spacing: 8) {
                        Image(uiImage: preview)
                            .resizable().scaledToFit()
                            .frame(maxWidth: 300, maxHeight: 300)
                            .shadow(color: .black.opacity(0.2), radius: 6, y: 2)
                        Text("\(editor.plan.count) photos · \(editor.plan.paperText) sheet, ready to cut")
                            .font(.caption2).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(12)
                    .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
                }

                GlassGroup(spacing: 6) {
                    VStack(spacing: 14) {
                        wide("Print sheet", "printer", style: .primary) { printSheet() }
                            .disabled(!editor.hasPhoto || state.selected == nil)
                        wide("Download print sheet", "square.and.arrow.down", style: .dark) { downloadSheet() }
                            .disabled(!editor.hasPhoto)
                        Text("Fits \(editor.plan.count) photos · \(editor.plan.paperText) @ 300 DPI")
                            .font(.caption).foregroundStyle(Color.ok)
                            .frame(maxWidth: .infinity)
                        wide("Download single photo", "photo", style: .ghost) { downloadSingle() }
                            .disabled(!editor.hasPhoto)
                        wide("Sheet with cut marks (JPG)", "square.grid.2x2", style: .ghost) { downloadCutMarks() }
                            .disabled(!editor.hasPhoto)
                        wide("Photo as PDF", "doc", style: .ghost) { downloadPDF() }
                            .disabled(!editor.hasPhoto)
                        wide("Start over", nil, style: .ghost) { editor.clear() }
                            .disabled(!editor.hasPhoto)
                    }
                }
                Text("Check the official photo rules of your country or embassy before you submit. Retouched or filtered photos get rejected.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            .padding(16)
        }
    }

    private var photoCheck: some View {
        VStack(alignment: .leading, spacing: 4) {
            StepLabel(text: "Photo check")
            if editor.face == nil {
                (Text("Tap ") + Text("Auto-fit face").bold().foregroundColor(.primary) + Text(" to check head size, tilt & centring."))
                    .font(.footnote).foregroundStyle(.secondary)
                    .padding(.bottom, 4)
            }
            ForEach(editor.checks) { row in
                HStack(alignment: .firstTextBaseline, spacing: 9) {
                    Image(systemName: row.state == .ok ? "checkmark.circle.fill" : row.state == .warn ? "exclamationmark.circle.fill" : "xmark.circle.fill")
                        .foregroundStyle(row.state == .ok ? Color(red: 0.18, green: 0.62, blue: 0.42)
                                         : row.state == .warn ? Color(red: 0.76, green: 0.53, blue: 0.05)
                                         : Color(red: 0.77, green: 0.27, blue: 0.23))
                    (Text(row.label) + Text(row.tip.map { " — \($0)" } ?? "").foregroundColor(.secondary))
                        .font(.subheadline)
                }
                .padding(.vertical, 3)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 14))
    }

    private var lightingPanel: some View {
        DisclosureGroup {
            VStack(alignment: .leading, spacing: 6) {
                Text("Brightness and contrast only. Official photos must not be retouched or filtered, so there is nothing else here.")
                    .font(.caption).foregroundStyle(.secondary)
                    .padding(.bottom, 4)
                LightSlider(title: "Brightness", value: $editor.lighting.bright, range: -50...50)
                LightSlider(title: "Contrast", value: $editor.lighting.contrast, range: -50...50)
                LightSlider(title: "Shadows", value: $editor.lighting.shadows, range: 0...50)
                LightSlider(title: "Highlights", value: $editor.lighting.highlights, range: 0...30)
                HStack(spacing: 8) {
                    Button("Auto") { editor.lighting = .auto }
                    Button("Reset") { editor.lighting = Lighting() }
                }
                .buttonStyle(.bordered)
                .font(.footnote)
                .padding(.top, 4)
            }
            .padding(.top, 8)
        } label: {
            Text("ADJUST LIGHTING").font(.caption.weight(.semibold)).tracking(0.8).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 12).padding(.vertical, 10)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
    }

    private enum WideStyle { case primary, dark, accent, ghost }

    @ViewBuilder
    private func wide(_ title: String, _ symbol: String?, style: WideStyle, action: @escaping () -> Void) -> some View {
        let label = Group {
            if let symbol { Label(title, systemImage: symbol) } else { Text(title) }
        }
        .frame(maxWidth: .infinity)
        // Liquid Glass on iOS 26 (see Glass.swift); the dark button keeps SnapForge's solid look.
        switch style {
        case .primary:
            Button(action: action) { label }.primaryActionStyle().controlSize(.large)
        case .dark:
            Button(action: action) { label }.buttonStyle(.borderedProminent).tint(Color.primary).controlSize(.large)
        case .accent:
            Button(action: action) { label }.secondaryActionStyle().tint(Color.brand).controlSize(.large)
        case .ghost:
            Button(action: action) { label }.secondaryActionStyle().controlSize(.large)
        }
    }

    // MARK: - Files and printing

    private func downloadSingle() {
        let p = editor.preset
        guard let photo = editor.photo(size: CGSize(width: p.w, height: p.h)) else { return }
        share(PassportEngine.jpeg(photo, dpi: p.dpi, minKb: p.minKb, maxKb: p.maxKb), name: JPEGFile.singleName(p),
              done: "Photo saved: \(p.w) × \(p.h) px. Upload this file to the online form.")
    }

    private func downloadSheet() {
        guard let sheet = editor.printSheet() else { return }
        share(PassportEngine.jpeg(sheet.image, dpi: 300), name: JPEGFile.sheetName(editor.preset, count: sheet.plan.count),
              done: "Print sheet saved: \(sheet.plan.count) photos on a 4×6 in sheet. Print at 100% (actual size) with “fit to page” off.")
    }

    private func downloadCutMarks() {
        guard let sheet = editor.cutMarksSheet() else { return }
        share(PassportEngine.jpeg(sheet, dpi: 300), name: JPEGFile.cutMarksName(editor.preset),
              done: "Print sheet saved. Print at 100% (actual size) with “fit to page” off.")
    }

    private func downloadPDF() {
        let p = editor.preset
        guard let photo = editor.photo(size: CGSize(width: p.w, height: p.h)) else { return }
        share(PassportEngine.pdf(photo, preset: p), name: JPEGFile.pdfName(p), done: "PDF downloaded")
    }

    private func share(_ data: Data, name: String, done: String) {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        do {
            try data.write(to: url)
            sharing = SharedFile(url: url, done: done)
        } catch {
            NSLog("PrintJet: couldn't write %@: %@", name, "\(error)")
        }
    }

    /// Opens the print screen with the same 4 × 6 in sheet "Download print sheet" saves, at its
    /// actual size and the way round SnapForge makes it (6 × 4 sideways when more photos fit):
    /// on 4 × 6 in photo paper it fills the page, on A4 it sits in the middle.
    private func printSheet() {
        guard let sheet = editor.printSheet(),
              let doc = PrintDocument.images([sheet.image], title: "Passport photos") else { return }
        var o = state.newDocumentOptions
        o.imageSize = .s4x6
        o.fillSheet = false
        o.scaling = .fit
        o.layout = .single
        o.orientation = sheet.plan.w > sheet.plan.h ? .landscape : .portrait
        o.margins = .none
        o.position = .center
        o.pageSet = .all
        o.sides = .one
        o.paperType = .photo
        o.quality = .best
        state.open(doc, temporaryOptions: o)
    }
}

/// "1 · UPLOAD PHOTO": SnapForge's section labels.
private struct StepLabel: View {
    var text: String
    var body: some View {
        Text(text.uppercased()).font(.caption.weight(.semibold)).tracking(0.8).foregroundStyle(.secondary)
    }
}

/// The editor frame (#pp-preview with #pp-guides): drag to move, pinch to zoom about the
/// fingers, within SnapForge's zoom range.
private struct PhotoFrame: View {
    @ObservedObject var editor: PassportEditor
    /// Where the photo was when the fingers came down; each change is applied to this.
    @State private var start: PhotoFit?

    var body: some View {
        let frame = editor.frame
        let rgb = editor.color.rgb
        GeometryReader { geo in
            let k = geo.size.width / frame.width
            ZStack(alignment: .topLeading) {
                Color(red: rgb.r, green: rgb.g, blue: rgb.b)
                if let image = editor.shown {
                    Image(uiImage: image)
                        .resizable()
                        .interpolation(.high)
                        .frame(width: image.size.width * editor.fit.scale * k, height: image.size.height * editor.fit.scale * k)
                        .offset(x: editor.fit.offX * k, y: editor.fit.offY * k)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height, alignment: .topLeading)
            .clipped()
            // Over the frame, not in the stack with the photo: the stack grows to the zoomed photo.
            .overlay(alignment: .topLeading) {
                if editor.showGuides {
                    PassportGuides(preset: editor.preset)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .allowsHitTesting(false)
                }
            }
            .contentShape(Rectangle())
            .gesture(
                SimultaneousGesture(DragGesture(minimumDistance: 0), MagnifyGesture())
                    .onChanged { v in
                        let s = start ?? editor.fit
                        start = s
                        var f = s
                        if let m = v.second {
                            let range = editor.zoomRange
                            let target = min(max(s.scale * m.magnification, range.lowerBound), range.upperBound)
                            f = f.zoomed(to: target, about: CGPoint(x: m.startAnchor.x * frame.width, y: m.startAnchor.y * frame.height))
                        }
                        if let d = v.first {
                            f = f.moved(dx: d.translation.width / k, dy: d.translation.height / k)
                        }
                        editor.fit = f
                    }
                    .onEnded { _ in start = nil }
            )
        }
        .aspectRatio(frame.width / frame.height, contentMode: .fit)
        .shadow(color: .black.opacity(0.15), radius: 10, y: 4)
        .accessibilityLabel("Passport photo. Drag to move, pinch to resize.")
    }
}

/// drawGuides(): the frame edge, crown and chin lines, the green eye line and the face oval.
/// The passport camera draws them too, all in [highlight] once the face lines up.
struct PassportGuides: View {
    var preset: PassportPreset
    var highlight: Color? = nil

    var body: some View {
        Canvas { ctx, size in
            let blue = highlight ?? Color(red: 91 / 255, green: 140 / 255, blue: 1)
            let green = Color(red: 58 / 255, green: 214 / 255, blue: 160 / 255)
            ctx.stroke(Path(CGRect(x: 0.5, y: 0.5, width: size.width - 1, height: size.height - 1)), with: .color(blue.opacity(0.9)), lineWidth: 1)
            let crown = size.height * preset.crownLine
            let chin = size.height * preset.chinLine
            let eyes = size.height * preset.eyeLine
            func line(_ y: CGFloat, _ color: Color) {
                var p = Path()
                p.move(to: CGPoint(x: 0, y: y))
                p.addLine(to: CGPoint(x: size.width, y: y))
                ctx.stroke(p, with: .color(color), style: StrokeStyle(lineWidth: 1, dash: [5, 5]))
            }
            line(crown, blue.opacity(0.55))
            line(chin, blue.opacity(0.55))
            line(eyes, green.opacity(0.85))
            let h = chin - crown, w = h * 0.74
            ctx.stroke(Path(ellipseIn: CGRect(x: size.width / 2 - w / 2, y: crown, width: w, height: h)),
                       with: .color(highlight ?? Color.white.opacity(0.7)), lineWidth: highlight == nil ? 1 : 2)
            // Each line's name on a small tag of its colour, readable over hair, skin or wall.
            func tag(_ name: String, _ y: CGFloat, _ color: Color) {
                let text = ctx.resolve(Text(name).font(.system(size: 10, weight: .semibold)).foregroundStyle(Color.black))
                let s = text.measure(in: size)
                let rect = CGRect(x: 4, y: y - s.height / 2 - 1.5, width: s.width + 10, height: s.height + 3)
                ctx.fill(Path(roundedRect: rect, cornerRadius: rect.height / 2), with: .color(color))
                ctx.draw(text, at: CGPoint(x: rect.midX, y: rect.midY), anchor: .center)
            }
            tag("crown", crown, blue)
            tag("eye line", eyes, green)
            tag("chin", chin, blue)
        }
    }
}

private struct LightSlider: View {
    var title: String
    @Binding var value: Int
    var range: ClosedRange<Int>

    var body: some View {
        HStack(spacing: 8) {
            Text(title).font(.footnote).foregroundStyle(.secondary).frame(width: 74, alignment: .leading)
            Slider(value: Binding(get: { Double(value) }, set: { value = Int($0.rounded()) }),
                   in: Double(range.lowerBound)...Double(range.upperBound), step: 1)
                .accessibilityLabel(title)
            Text("\(value)").font(.footnote.monospacedDigit()).frame(width: 28, alignment: .trailing)
        }
    }
}

private struct SharedFile: Identifiable {
    let url: URL
    /// Shown once the file has been saved or sent.
    var done: String?
    var id: String { url.path }
}

/// The system share sheet: Save Image, Save to Files, AirDrop, WhatsApp, Mail…
struct ShareSheet: UIViewControllerRepresentable {
    var items: [Any]
    var onFinish: ((Bool) -> Void)? = nil

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: items, applicationActivities: nil)
        controller.completionWithItemsHandler = { [items, onFinish] activity, completed, _, _ in
            Eco.shared.shared(activity, completed, items)
            onFinish?(completed)
        }
        return controller
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// The iPhone's own camera for one photo, in the app.
struct CameraPicker: UIViewControllerRepresentable {
    var front = true
    /// The photo, and its focal length as on film of 35 mm if the camera said it: a UIImage doesn't carry that.
    var onPhoto: (UIImage, Int?) -> Void
    @Environment(\.dismiss) private var dismiss

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        if front, UIImagePickerController.isCameraDeviceAvailable(.front) { picker.cameraDevice = .front }
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: CameraPicker
        init(_ parent: CameraPicker) { self.parent = parent }

        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            let exif = (info[.mediaMetadata] as? [String: Any])?[kCGImagePropertyExifDictionary as String] as? [String: Any]
            let focal = (exif?[kCGImagePropertyExifFocalLenIn35mmFilm as String] as? NSNumber)?.intValue
            if let image = info[.originalImage] as? UIImage { parent.onPhoto(image, focal) }
            parent.dismiss()
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { parent.dismiss() }
    }
}
