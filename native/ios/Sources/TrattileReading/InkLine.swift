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
        let rendered = try snapshot.renderReadingRegion(region)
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
        var columns = [Bool](repeating: false, count: w)
        for y in 0..<h {
            for x in 0..<w where gray[y * w + x] < 250 {
                filled += 1
                top = min(y, top)
                bottom = max(y, bottom)
                left = min(x, left)
                right = max(x, right)
                columns[x] = true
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
        gap = 0
        for occupied in columns[left...right] {
            gap = occupied ? 0 : gap + 1
            if gap > height { review = true }
        }
        if !review {
            review = hasDetachedInk(&gray, width: w, row: top + 2 * height / 3, filled: filled)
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

    // A raised mark can overlap the base in both projections. Follow actual ink
    // from the lower third of the line using eight-connected horizontal runs.
    // Only the scratch mask is consumed. The caller has ruled out edge contact.
    private static func hasDetachedInk(_ gray: inout [UInt8], width: Int, row: Int, filled: Int) -> Bool {
        var pending = [Int]()
        var remaining = filled
        let neighbors = [-width, width]
        for seed in (row * width)..<((row + 1) * width) where gray[seed] < 250 {
            pending.append(seed)
            while let point = pending.popLast() {
                guard gray[point] < 250 else { continue }
                var left = point, right = point
                while gray[left - 1] < 250 { left -= 1 }
                while gray[right + 1] < 250 { right += 1 }
                for i in left...right { gray[i] = 255 }
                remaining -= right - left + 1
                for offset in neighbors {
                    var inside = false
                    for i in (left - 1 + offset)...(right + 1 + offset) {
                        if gray[i] < 250 && !inside {
                            // Bound scratch space even for a highly fragmented selection.
                            if pending.count == 2 * width { return true }
                            pending.append(i)
                        }
                        inside = gray[i] < 250
                    }
                }
            }
        }
        return remaining != 0
    }
}
