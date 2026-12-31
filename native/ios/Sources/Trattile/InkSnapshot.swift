import CryptoKit
import PencilKit

public enum InkCrop { case page, ink }

/// Immutable content, independent of the original view. Revision numbers are session-local.
public struct InkSnapshot: Sendable {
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

    /// Render a strict page-space rectangle on white. Allocate an independent buffer with
    /// no background content, surrounding pixels, editable samples or view decoration.
    public func renderRegion(_ region: CGRect) throws -> UIImage {
        guard region.origin.x.isFinite, region.origin.y.isFinite, region.size.width >= 1,
              region.size.height >= 1, region.size.width.isFinite, region.size.height.isFinite,
              page.rect.contains(region) else { throw InkFailure.invalidOutput }
        let scale = min(4, 1536 / max(region.width, region.height))
        let size = CGSize(width: max(1, floor(region.width * scale)), height: max(1, floor(region.height * scale)))
        let rect = CGRect(origin: .zero, size: size)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            UIColor.white.setFill()
            context.fill(rect)
            UITraitCollection(userInterfaceStyle: .light).performAsCurrent {
                drawing.image(from: region, scale: scale).draw(in: rect)
            }
        }
    }

    /// Keep the sampling scale and origin independent of blank margins. Only
    /// tighten when every intersecting render bound fits, including a white
    /// border. A clipped selection must retain its exact edges for review.
    package func renderReadingRegion(_ region: CGRect) throws -> UIImage {
        guard region.width >= 1, region.height >= 1, page.rect.contains(region) else {
            throw InkFailure.invalidOutput
        }
        var bounds = CGRect.null
        for stroke in drawing.strokes {
            let box = stroke.renderBounds
            guard region.intersects(box) else { continue }
            guard region.contains(box) else { return try renderRegion(region) }
            bounds = bounds.union(box)
        }
        if !bounds.isNull {
            let frame = bounds.insetBy(dx: -3, dy: -3).integral
            if region.contains(frame) { return try renderRegion(frame) }
        }
        return try renderRegion(region)
    }

    /// For explicit, whole-stroke recognition only. Never pass a masked or cropped path
    /// to a stroke engine. The pixel route remains available for those selections.
    @available(iOS 17, *)
    package func wholeStrokes(in region: CGRect) -> PKDrawing? {
        guard page.rect.contains(region) else { return nil }
        var subset = [PKStroke]()
        var budget = 50_000
        for stroke in drawing.strokes where region.intersects(stroke.renderBounds) {
            guard region.contains(stroke.renderBounds), stroke.mask == nil,
                  stroke.ink.inkType == .pen || stroke.ink.inkType == .monoline,
                  stroke.path.count <= budget else { return nil }
            var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, alpha: CGFloat = 0
            guard stroke.ink.color.getRed(&r, green: &g, blue: &b, alpha: &alpha),
                  alpha == 1, max(r, g, b) < 0.85 else { return nil }
            budget -= stroke.path.count
            for sample in stroke.path {
                guard sample.opacity > 0, region.contains(sample.location.applying(stroke.transform)) else { return nil }
            }
            subset.append(stroke)
        }
        return subset.isEmpty ? nil : PKDrawing(strokes: subset)
    }

    private struct Draft: Codable {
        let format: String
        let page: InkPage
        let drawing: Data
        let inks: [String]?
    }

    /// Editable, same-platform data. Includes raw stroke samples. Keep it private.
    public func draft() throws -> Data {
        guard strokeCount <= 4096 else { throw InkFailure.limitExceeded }
        let draft = Draft(format: "Trattile.PencilKit.2", page: page,
                          drawing: PKDrawing(strokes: drawing.strokes).dataRepresentation(),
                          inks: drawing.strokes.map { $0.ink.inkType.rawValue })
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
              ["Trattile.PencilKit.1", "Trattile.PencilKit.2"].contains(draft.format) else { throw InkFailure.invalidDraft }
        guard draft.page == page else { throw InkFailure.wrongPage }
        guard var value = try? PKDrawing(data: draft.drawing), value.strokes.count <= 4096
        else { throw InkFailure.invalidDraft }
        if #available(iOS 17, *), value.requiredContentVersion.rawValue > InkBrush.version.rawValue {
            throw InkFailure.invalidDraft
        }
        let allowed = Set(InkBrush.available.compactMap(\.ink))
        if draft.format == "Trattile.PencilKit.2" {
            var strokes = value.strokes
            guard let names = draft.inks, names.count == strokes.count else { throw InkFailure.invalidDraft }
            for index in strokes.indices where names[index] != strokes[index].ink.inkType.rawValue {
                // Some PencilKit versions archive monoline as pen, changing its rendered edge.
                guard #available(iOS 17, *), names[index] == PKInkingTool.InkType.monoline.rawValue,
                      strokes[index].ink.inkType == .pen else { throw InkFailure.invalidDraft }
                strokes[index].ink = PKInk(.monoline, color: strokes[index].ink.color)
            }
            value = PKDrawing(strokes: strokes)
        }
        for stroke in value.strokes {
            let rect = stroke.renderBounds
            let t = stroke.transform
            guard allowed.contains(stroke.ink.inkType),
                  [rect.origin.x, rect.origin.y, rect.width, rect.height, t.a, t.b, t.c, t.d, t.tx, t.ty].allSatisfy(\.isFinite)
            else { throw InkFailure.invalidDraft }
            if draft.format == "Trattile.PencilKit.1", stroke.mask != nil || stroke.ink.inkType != .pen {
                throw InkFailure.invalidDraft
            }
        }
        return InkSnapshot(page: page, revision: 0, drawing: value)
    }
}
