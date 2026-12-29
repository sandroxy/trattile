import PencilKit

/// A sweep can miss every stroke. Its end is explicit even when no drawing change is emitted.
final class StrokeEraser: UIView {
    var diameter: CGFloat = 36
    var stylusOnly = false
    var onBegin: (() -> Void)?
    var onEnd: ((CGPath?) -> Void)?
    private var contact: UITouch?
    private let preview = CAShapeLayer()
    private var trace = CGMutablePath()
    var isDrawing: Bool { contact != nil }

    override init(frame: CGRect) {
        super.init(frame: frame)
        isOpaque = false
        clipsToBounds = true
        preview.lineCap = .round
        preview.lineJoin = .round
        preview.fillColor = nil
        preview.strokeColor = UIColor.systemGray.withAlphaComponent(0.28).cgColor
        layer.addSublayer(preview)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard contact == nil, let touch = touches.first, !stylusOnly || touch.type == .pencil else { return }
        contact = touch
        trace = CGMutablePath()
        let point = touch.preciseLocation(in: self)
        trace.move(to: point)
        trace.addLine(to: CGPoint(x: point.x + 0.01, y: point.y))
        preview.lineWidth = diameter
        preview.path = trace
        onBegin?()
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = contact, touches.contains(touch) else { return }
        for sample in event?.coalescedTouches(for: touch) ?? [touch] {
            trace.addLine(to: sample.preciseLocation(in: self))
        }
        preview.path = trace
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = contact, touches.contains(touch) else { return }
        touchesMoved(touches, with: event)
        contact = nil
        preview.path = nil
        onEnd?(trace)
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { cancel() }

    func cancel() {
        guard contact != nil else { return }
        contact = nil
        preview.path = nil
        onEnd?(nil)
    }

    static func hits(_ stroke: PKStroke, sweep: CGPath, diameter: CGFloat) -> Bool {
        let area = sweep.boundingBoxOfPath.insetBy(dx: -diameter / 2, dy: -diameter / 2)
        guard area.intersects(stroke.renderBounds) else { return false }
        let points = stroke.path.interpolatedPoints(by: .distance(max(0.25, min(3, diameter / 4))))
        var outlines = [Int: CGPath]()
        for point in points {
            let width = Int(ceil(max(point.size.width, point.size.height)))
            if outlines[width] == nil {
                outlines[width] = sweep.copy(strokingWithWidth: diameter + CGFloat(width), lineCap: .round,
                                             lineJoin: .round, miterLimit: 1)
            }
            if outlines[width]?.contains(point.location.applying(stroke.transform)) == true { return true }
        }
        return false
    }
}
