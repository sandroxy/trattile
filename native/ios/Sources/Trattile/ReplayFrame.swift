import PencilKit

/// Rasterize immutable native ink only when the completed prefix or display resolution changes.
struct ReplayFrame {
    struct Key: Equatable {
        let count: Int
        let scale: CGFloat
    }

    let key: Key
    let prefix: UIImage?
    let active: UIImage?
    let reveal: StrokeReveal?

    init(snapshot: InkSnapshot, key: Key) {
        self.key = key
        let strokes = snapshot.drawing.strokes
        func image(_ marks: [PKStroke]) -> UIImage {
            var result: UIImage!
            UITraitCollection(userInterfaceStyle: .light).performAsCurrent {
                result = PKDrawing(strokes: marks).image(from: snapshot.page.rect, scale: key.scale)
            }
            return result
        }
        prefix = key.count == 0 ? nil : image(Array(strokes.prefix(key.count)))
        // Do not trace masked ink, even via the motion or timing of a preview tip.
        if key.count < strokes.count, strokes[key.count].mask == nil {
            let stroke = strokes[key.count]
            active = image([stroke])
            reveal = StrokeReveal(stroke)
        } else {
            active = nil
            reveal = nil
        }
    }
}

/// Reveal native pixels in path order. The centerline is only a clip and never an ink source.
struct StrokeReveal {
    private struct Point {
        let location: CGPoint
        let fraction: Double
    }
    private var points = [Point]()
    private(set) var width: CGFloat = 1

    init(_ stroke: PKStroke) {
        let path = stroke.path
        let transform = stroke.transform
        let scale = max(hypot(transform.a, transform.b), hypot(transform.c, transform.d))
        guard path.count > 1, let duration = path.last?.timeOffset, duration.isFinite, duration > 0 else { return }
        let steps = min(4096, path.count - 1)
        for i in 0...steps {
            let sample = path.interpolatedPoint(at: CGFloat(path.count - 1) * CGFloat(i) / CGFloat(steps))
            let location = sample.location.applying(transform)
            let size = max(sample.size.width, sample.size.height) * scale
            guard location.x.isFinite, location.y.isFinite, size.isFinite, sample.timeOffset.isFinite else {
                points.removeAll()
                return
            }
            width = max(width, 2 * size)
            points.append(Point(location: location, fraction: sample.timeOffset / duration))
        }
    }

    func mask(at fraction: Double) -> CGPath? {
        guard let first = points.first else { return nil }
        let path = CGMutablePath()
        path.move(to: first.location)
        var previous = first
        for point in points.dropFirst() {
            if point.fraction > fraction {
                let t = max(0, (fraction - previous.fraction) / max(0.000001, point.fraction - previous.fraction))
                let a = previous.location, b = point.location
                path.addLine(to: CGPoint(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t))
                break
            }
            path.addLine(to: point.location)
            previous = point
        }
        return path.copy(strokingWithWidth: width, lineCap: .round, lineJoin: .round, miterLimit: 1)
    }
}
