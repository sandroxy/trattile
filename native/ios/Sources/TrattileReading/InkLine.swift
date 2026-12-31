import UIKit
import PencilKit
import Trattile

public enum InkReadingIssue: Error, Equatable, Sendable {
    case empty, multipleLines, tooWide, unavailable, noResult
}

/// One explicit region of a confirmed page. Its image is the exact white-backed OCR input.
/// A layout warning is a reason to ask for review, never evidence of an equation.
public struct InkLine: Sendable {
    public let image: UIImage
    public let region: CGRect
    public let requiresLayoutReview: Bool
    let drawing: PKDrawing?
    let isSparse: Bool

    public init(snapshot: InkSnapshot, region: CGRect, allowWholeStrokes: Bool = false) throws {
        let rendered = try snapshot.renderRegion(region)
        let crop = try Self.crop(rendered)
        self.region = region
        image = crop.image
        requiresLayoutReview = crop.review
        isSparse = crop.sparse
        #if compiler(>=6.4)
        if allowWholeStrokes, #available(iOS 27, *) {
            drawing = snapshot.wholeStrokes(in: region)
        } else { drawing = nil }
        #else
        drawing = nil
        #endif
    }

    static func crop(_ image: UIImage) throws -> (image: UIImage, review: Bool, sparse: Bool) {
        guard let cg = image.cgImage, cg.width <= 1536, cg.height <= 1536 else { throw InkReadingIssue.unavailable }
        let w = cg.width, h = cg.height
        var gray = [UInt8](repeating: 255, count: w * h)
        try gray.withUnsafeMutableBytes { bytes in
            guard let canvas = CGContext(data: bytes.baseAddress, width: w, height: h, bitsPerComponent: 8,
                                         bytesPerRow: w, space: CGColorSpaceCreateDeviceGray(),
                                         bitmapInfo: CGImageAlphaInfo.none.rawValue) else { throw InkReadingIssue.unavailable }
            canvas.setFillColor(gray: 1, alpha: 1)
            canvas.fill(CGRect(x: 0, y: 0, width: w, height: h))
            canvas.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        }
        var top = h, bottom = -1, left = w, right = -1
        var filled = 0
        var rows = [Bool](repeating: false, count: h)
        var low = [Int](repeating: -1, count: w)
        var high = [Int](repeating: h, count: w)
        for y in 0..<h {
            for x in 0..<w where gray[y * w + x] < 250 {
                filled += 1
                top = min(y, top)
                bottom = max(y, bottom)
                left = min(x, left)
                right = max(x, right)
                low[x] = y
                high[x] = min(y, high[x])
                rows[y] = true
            }
        }
        guard bottom >= top else { throw InkReadingIssue.empty }
        let width = right - left + 1, height = bottom - top + 1
        // An edge contact can be a clipped digit. Never infer the missing content.
        var review = left == 0 || right == w - 1 || top == 0 || bottom == h - 1
        var gap = 0
        for y in top...bottom {
            if rows[y] { gap = 0; continue }
            gap += 1
            if gap * 8 > height && y - gap + 1 - top > height / 5 && bottom - y > height / 5 {
                throw InkReadingIssue.multipleLines
            }
        }
        guard width <= 32 * height else { throw InkReadingIssue.tooWide }
        var start = left
        for x in left...(right + 1) where x > right || low[x] < 0 {
            if !review, start < x {
                let upper = high[start..<x].min()!, lower = low[start..<x].max()!
                // A raised cluster, a detached dot or a long gap needs visual interpretation.
                if lower < bottom - height / 3 || upper > top + 2 * height / 3 { review = true }
                // Separated bands can be a division sign, equality or stacked notation.
                var blank = 0
                for y in upper...lower {
                    let offset = y * w
                    let present = (start..<x).contains { gray[offset + $0] < 250 }
                    blank = present ? 0 : blank + 1
                    if blank >= max(2, height / 24) { review = true; break }
                }
            }
            start = x + 1
        }
        gap = 0
        for column in low[left...right] {
            gap = column < 0 ? gap + 1 : 0
            if gap > height { review = true }
        }
        let padding = max(2, height / 8)
        let size = CGSize(width: width + 2 * padding, height: height + 2 * padding)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        let result = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            image.draw(at: CGPoint(x: padding - left, y: padding - top))
        }
        return (result, review, filled * 7 < width * height)
    }
}
