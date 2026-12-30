import PencilKit

extension InkGuide {
    /// Keep the predicted guide and the committed path in the same page coordinates.
    func points(from a: CGPoint, to b: CGPoint) -> [CGPoint] {
        let dx = b.x - a.x, dy = b.y - a.y
        guard hypot(dx, dy) > 0.5 else { return [] }
        if self == .line { return [a, b] }
        guard abs(dx) > 0.5, abs(dy) > 0.5 else { return [] }
        if self == .rectangle {
            return [a, CGPoint(x: b.x, y: a.y), b, CGPoint(x: a.x, y: b.y), a]
        }
        let steps = Int(min(360, max(48, hypot(dx, dy) / 4)))
        return (0...steps).map { i in
            let angle = 2 * CGFloat.pi * CGFloat(i) / CGFloat(steps)
            return CGPoint(x: a.x + dx * (1 + cos(angle)) / 2, y: a.y + dy * (1 + sin(angle)) / 2)
        }
    }

    func stroke(from a: CGPoint, to b: CGPoint, tool: InkTool) -> PKStroke? {
        let path = points(from: a, to: b)
        guard path.count > 1, let pen = tool.native as? PKInkingTool else { return nil }
        var samples = [PKStrokePoint]()
        // Duplicate corners to constrain the cubic interpolation of a PencilKit path.
        for (index, point) in path.enumerated() {
            // PencilKit's selection and erasure also need samples along long straight edges.
            if index > 0 && self != .ellipse {
                let prior = path[index - 1]
                let dx = point.x - prior.x, dy = point.y - prior.y
                let steps = max(1, min(2048, Int(hypot(dx, dy) / 4)))
                for i in 1..<steps {
                    let t = CGFloat(i) / CGFloat(steps)
                    let p = CGPoint(x: prior.x + t * dx, y: prior.y + t * dy)
                    samples.append(PKStrokePoint(location: p, timeOffset: Double(samples.count) / 120,
                        size: CGSize(width: tool.width, height: tool.width), opacity: 1, force: 1,
                        azimuth: 0, altitude: .pi / 2))
                }
            }
            for _ in 0..<(self == .ellipse ? 1 : 3) {
                samples.append(PKStrokePoint(location: point, timeOffset: Double(samples.count) / 120,
                    size: CGSize(width: tool.width, height: tool.width), opacity: 1, force: 1,
                    azimuth: 0, altitude: .pi / 2))
            }
        }
        return PKStroke(ink: PKInk(pen.inkType, color: pen.color),
                        path: PKStrokePath(controlPoints: samples, creationDate: Date()))
    }
}

/// Handles explicit geometric tools only. Freehand ink remains entirely native.
@MainActor final class GuideSurface: UIControl {
    weak var editor: InkCanvas?
    private var touch: UITouch?
    private var start = CGPoint.zero
    private var activeTool: InkTool?
    private let preview = CAShapeLayer()
    private let cursor = CAShapeLayer()
    var isDrawing: Bool { touch != nil }

    override init(frame: CGRect) {
        super.init(frame: frame)
        isMultipleTouchEnabled = true
        isAccessibilityElement = false
        isOpaque = false
        clipsToBounds = true
        preview.fillColor = nil
        preview.lineJoin = .round
        preview.lineCap = .round
        layer.addSublayer(preview)
        cursor.fillColor = nil
        layer.addSublayer(cursor)
        let hover = UIHoverGestureRecognizer(target: self, action: #selector(hovered))
        hover.allowedTouchTypes = [NSNumber(value: UITouch.TouchType.pencil.rawValue)]
        addGestureRecognizer(hover)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    @objc private func hovered(_ recognizer: UIHoverGestureRecognizer) {
        cursor.path = nil
        guard !isDrawing, let tool = editor?.tool,
              recognizer.state == .began || recognizer.state == .changed else { return }
        if #available(iOS 17.5, *), !UIPencilInteraction.prefersHoverToolPreview { return }
        let point = recognizer.location(in: self)
        let unit = 1 / max(0.001, transform.a)
        let radius = max(tool.width / 2, 3 * unit)
        cursor.strokeColor = tintColor.cgColor
        cursor.lineWidth = 1.4 * unit
        cursor.path = UIBezierPath(ovalIn: CGRect(x: point.x - radius, y: point.y - radius,
                                                   width: radius * 2, height: radius * 2)).cgPath
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let editor, editor.tool.guide != nil else { return }
        let pencil = touches.first { $0.type == .pencil }
        guard let input = pencil ?? (editor.stylusOnly ? nil : touches.first) else { return }
        if let touch, touch.type == .pencil || input.type != .pencil { return }
        touch = input
        cursor.path = nil
        preview.path = nil
        activeTool = editor.tool
        start = input.location(in: self)
        editor.guideBegan()
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch, touches.contains(touch), let tool = activeTool, let guide = tool.guide,
              let pen = tool.native as? PKInkingTool else { return }
        let path = CGMutablePath()
        path.addLines(between: guide.points(from: start, to: touch.location(in: self)))
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        preview.path = path
        preview.strokeColor = pen.color.cgColor
        preview.lineWidth = tool.width
        CATransaction.commit()
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch, touches.contains(touch), let tool = activeTool else { return }
        let end = touch.location(in: self)
        let stroke = tool.guide?.stroke(from: start, to: end, tool: tool)
        if stroke != nil, touch.type == .pencil, #available(iOS 17.5, *) {
            let feedback = UICanvasFeedbackGenerator(view: self)
            feedback.pathCompleted(at: end)
        }
        complete(stroke)
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let touch, touches.contains(touch) { cancel() }
    }

    func cancel() {
        cursor.path = nil
        if isDrawing { complete(nil) }
    }

    private func complete(_ stroke: PKStroke?) {
        preview.path = nil
        touch = nil
        activeTool = nil
        editor?.guideEnded(stroke)
    }
}
