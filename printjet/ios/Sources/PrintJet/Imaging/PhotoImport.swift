import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

/// A photo from the picker as its own file (HEIC, JPEG, ProRAW…), copied into PhotoFiles.
/// Loading the file instead of `Data` keeps a 48 MP photo out of memory until it is decoded at
/// the size a sheet needs.
struct PickedPhotoFile: Transferable {
    let url: URL

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .image) { received in
            // The received file is removed when this returns: keep a copy (a clone on APFS).
            let dest = PhotoFiles.newURL(extension: received.file.pathExtension)
            try FileManager.default.copyItem(at: received.file, to: dest)
            return PickedPhotoFile(url: dest)
        }
    }
}

enum PhotoImport {

    /// The picked photos, in order, as file-backed sources. Photos that can't be read are left out.
    static func sources(_ items: [PhotosPickerItem]) async -> [PhotoSource] {
        var out: [PhotoSource] = []
        for item in items {
            if let url = await file(item), let source = PhotoSource(file: url, ownsFile: true) {
                out.append(source)
            }
        }
        return out
    }

    /// One picked photo decoded upright with its long side at most [maxPixel], for tools that
    /// work on pixels (the passport maker works at 1600 px).
    static func image(_ item: PhotosPickerItem, maxPixel: Int) async -> UIImage? {
        guard let url = await file(item) else { return nil }
        return await DecodeGate.background { () -> UIImage? in
            defer { try? FileManager.default.removeItem(at: url) }
            return PhotoSource(file: url, ownsFile: false)?.decode(maxPixel: maxPixel).map { UIImage(cgImage: $0) }
        }
    }

    static func file(_ item: PhotosPickerItem) async -> URL? {
        if let picked = try? await item.loadTransferable(type: PickedPhotoFile.self) { return picked.url }
        // Some providers offer only data: write it out rather than decode it whole.
        guard let data = try? await item.loadTransferable(type: Data.self) else { return nil }
        let ext = item.supportedContentTypes.first?.preferredFilenameExtension ?? "jpg"
        let url = PhotoFiles.newURL(extension: ext)
        do { try data.write(to: url); return url } catch { return nil }
    }
}
