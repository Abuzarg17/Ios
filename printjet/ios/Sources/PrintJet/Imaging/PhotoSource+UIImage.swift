import UIKit

extension PhotoSource {
    /// A picture made in the app (the passport sheet, screenshot samples), turned upright.
    convenience init?(_ image: UIImage) {
        if image.imageOrientation == .up, let cg = image.cgImage {
            self.init(image: cg)
            return
        }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let px = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        guard px.width >= 1, px.height >= 1,
              let cg = UIGraphicsImageRenderer(size: px, format: format).image(actions: { _ in
                  image.draw(in: CGRect(origin: .zero, size: px))
              }).cgImage else { return nil }
        self.init(image: cg)
    }
}
