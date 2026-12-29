import CryptoKit
import PencilKit

public enum InkCrop { case page, ink }

/// Immutable content, independent of the original view. Revision numbers are session-local.
public struct InkSnapshot {
    public let page: InkPage
    public let revision: Int
    let drawing: PKDrawing

    public init(page: InkPage) {
        self.init(page: page, revision: 0, drawing: PKDrawing())
    }

    init(page: InkPage, revision: Int, drawing: PKDrawing) {
        self.page = page
        self.revision = revision
        self.drawing = drawing
    }

    public var strokeCount: Int { drawing.strokes.count }

    /// Visible brush bounds in page units, nil when there is no visible ink.
    public var inkBounds: CGRect? {
        let rect = drawing.bounds.intersection(page.rect)
        return rect.isEmpty ? nil : rect
    }

    /// Transparent ink centered without stretching. Dimensions and padding are in output pixels.
    public func render(width: Int, height: Int, crop: InkCrop = .page, padding: Int = 0) throws -> UIImage {
        guard (1...8192).contains(width), (1...8192).contains(height), width * height <= 12_000_000,
              padding >= 0, padding <= (min(width, height) - 1) / 2 else { throw InkFailure.invalidOutput }
        guard let source = crop == .page ? page.rect : inkBounds else { throw InkFailure.noInk }
        let scale = min(CGFloat(width - 2 * padding) / source.width, CGFloat(height - 2 * padding) / source.height)
        let output = CGSize(width: width, height: height)
        let size = CGSize(width: source.width * scale, height: source.height * scale)
        let rect = CGRect(x: (output.width - size.width) / 2, y: (output.height - size.height) / 2,
                          width: size.width, height: size.height)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: output, format: format).image { context in
            guard strokeCount != 0 else { return }
            context.cgContext.clip(to: rect)
            UITraitCollection(userInterfaceStyle: .light).performAsCurrent {
                drawing.image(from: source, scale: scale).draw(in: rect)
            }
        }
    }

    public func png(width: Int, height: Int, crop: InkCrop = .page, padding: Int = 0) throws -> Data {
        guard let data = try render(width: width, height: height, crop: crop, padding: padding).pngData()
        else { throw InkFailure.invalidOutput }
        return data
    }

    private struct Draft: Codable {
        let format: String
        let page: InkPage
        let drawing: Data
    }

    /// Editable, same-platform data. Includes raw stroke samples. Keep it private.
    public func draft() throws -> Data {
        guard strokeCount <= 4096 else { throw InkFailure.limitExceeded }
        let draft = Draft(format: "Trattile.PencilKit.1", page: page,
                          drawing: PKDrawing(strokes: drawing.strokes).dataRepresentation())
        let body = try PropertyListEncoder().encode(draft)
        guard body.count + 32 <= 16 * 1024 * 1024 else { throw InkFailure.limitExceeded }
        return body + Data(SHA256.hash(data: body))
    }

    /// A checksum detects corruption. Only restore trusted data written by this library.
    public static func restore(page: InkPage, data: Data) throws -> InkSnapshot {
        guard (33...16 * 1024 * 1024).contains(data.count) else { throw InkFailure.invalidDraft }
        let body = data.dropLast(32)
        guard data.suffix(32).elementsEqual(SHA256.hash(data: body)),
              let draft = try? PropertyListDecoder().decode(Draft.self, from: body),
              draft.format == "Trattile.PencilKit.1" else { throw InkFailure.invalidDraft }
        guard draft.page == page else { throw InkFailure.wrongPage }
        guard let value = try? PKDrawing(data: draft.drawing), value.strokes.count <= 4096,
              value.strokes.allSatisfy({ $0.mask == nil && $0.ink.inkType == .pen && !$0.renderBounds.isInfinite })
        else { throw InkFailure.invalidDraft }
        return InkSnapshot(page: page, revision: 0, drawing: value)
    }
}
