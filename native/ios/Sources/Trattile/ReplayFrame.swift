import PencilKit

/// An immutable display unit. Completed ink and the partial stroke are installed together.
struct ReplayFrame {
    struct Key: Equatable {
        let count: Int
        let scale: CGFloat
        var fraction: Double = 0

        func sharesPrefix(with other: Key) -> Bool {
            count == other.count && scale == other.scale
        }
    }

    let key: Key
    let prefix: UIImage?
    let active: UIImage?
    let activeRect: CGRect

    init(snapshot: InkSnapshot, key: Key, reusing previous: ReplayFrame? = nil) {
        self.key = key
        let page = snapshot.page.rect
        func image(_ marks: [PKStroke], _ rect: CGRect) -> UIImage {
            var result: UIImage!
            UITraitCollection(userInterfaceStyle: .light).performAsCurrent {
                result = PKDrawing(strokes: marks).image(from: rect, scale: key.scale)
            }
            return result
        }
        let strokes = snapshot.drawing.strokes
        if let previous, key.sharesPrefix(with: previous.key) {
            prefix = previous.prefix
        } else {
            prefix = key.count == 0 ? nil : image(Array(strokes.prefix(key.count)), page)
        }
        // Render only samples reached by the clock. Clipping an image of the full
        // stroke can reveal its return path or the shape of a much wider future tip.
        guard key.fraction > 0, key.count < strokes.count,
              let mark = Self.partial(strokes[key.count], fraction: key.fraction) else {
            activeRect = .zero
            active = nil
            return
        }
        let scale = key.scale
        let pixels = mark.renderBounds.applying(CGAffineTransform(scaleX: scale, y: scale))
            .insetBy(dx: -2, dy: -2).integral
        activeRect = pixels.applying(CGAffineTransform(scaleX: 1 / scale, y: 1 / scale)).intersection(page)
        active = activeRect.isEmpty ? nil : image([mark], activeRect)
    }

    static func partial(_ stroke: PKStroke, fraction: Double) -> PKStroke? {
        // A masked stroke appears only once complete, with its original mask.
        guard stroke.mask == nil, fraction > 0 else { return nil }
        let path = stroke.path
        guard path.count > 1, let duration = path.last?.timeOffset,
              duration.isFinite, duration > 0, fraction < 1 else { return stroke }
        let time = fraction * duration
        var low = 0, high = path.count
        while low < high {
            let mid = low + (high - low) / 2
            if path[mid].timeOffset <= time { low = mid + 1 } else { high = mid }
        }
        guard low > 0 else { return nil }
        guard low < path.count else { return stroke }
        var samples = Array(path.prefix(low))
        let a = path[low - 1].timeOffset, b = path[low].timeOffset
        if time > a, b > a {
            samples.append(path.interpolatedPoint(at: CGFloat(low - 1) + CGFloat((time - a) / (b - a))))
        }
        var result = stroke
        result.path = PKStrokePath(controlPoints: samples, creationDate: path.creationDate)
        return result
    }
}
