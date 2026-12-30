import UIKit

/// Transient overlay. Mount over an aspect-fit page. No connection to an editor or a snapshot.
@MainActor public final class InkPointer: UIView {
    public enum Mode { case laser, spotlight, fading }
    public let page: InkPage
    public var mode: Mode = .laser { didSet { if oldValue != mode { clear() } } }
    public var stylusOnly = false { didSet { if oldValue != stylusOnly { clear() } } }
    /// Opt in to Pencil hover for the laser and spotlight. Contact and fading ink are unaffected.
    public var allowsStylusHover = false {
        didSet {
            hover.isEnabled = allowsStylusHover
            if !allowsStylusHover { updateHover(nil) }
        }
    }
    /// Opaque sRGB color.
    public private(set) var colorArgb: UInt32 = 0xffff304b
    /// Hold time after lifting fading ink, before its 600 ms dissolve.
    public private(set) var holdMillis = 1200

    public func setColorArgb(_ value: UInt32) throws {
        guard value >> 24 == 255 else { throw InkFailure.invalidConfiguration }
        colorArgb = value
        setNeedsDisplay()
    }

    public func setHoldMillis(_ value: Int) throws {
        guard (0...10000).contains(value) else { throw InkFailure.invalidConfiguration }
        holdMillis = value
    }

    private final class Trace {
        let start: CGPoint
        let path = UIBezierPath()
        var count = 1
        var fadeAt: TimeInterval = 0
        init(_ point: CGPoint) {
            start = point
            path.move(to: point)
            path.lineCapStyle = .round
            path.lineJoinStyle = .round
        }
    }

    private var active: UITouch?
    private var spot: CGPoint?
    private let hover = UIHoverGestureRecognizer()
    private var hoverPoint: CGPoint?
    private var trace: Trace?
    private var fading = [Trace]()
    private var wake: Timer?
    private var area = CGRect.zero
    private var color: UIColor {
        UIColor(red: CGFloat((colorArgb >> 16) & 255) / 255, green: CGFloat((colorArgb >> 8) & 255) / 255,
                blue: CGFloat(colorArgb & 255) / 255, alpha: 1)
    }

    public init(page: InkPage) {
        self.page = page
        super.init(frame: .zero)
        isOpaque = false
        isMultipleTouchEnabled = true
        hover.isEnabled = false
        hover.addTarget(self, action: #selector(hovered))
        hover.allowedTouchTypes = [NSNumber(value: UITouch.TouchType.pencil.rawValue)]
        addGestureRecognizer(hover)
        NotificationCenter.default.addObserver(self, selector: #selector(clear),
                                               name: UIApplication.willResignActiveNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(sceneLeaving),
                                               name: UIScene.willDeactivateNotification, object: nil)
    }

    @objc private func sceneLeaving(_ event: Notification) {
        if let scene = event.object as? UIWindowScene, scene === window?.windowScene { clear() }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    public override func layoutSubviews() {
        super.layoutSubviews()
        let scale = min(bounds.width / page.rect.width, bounds.height / page.rect.height)
        let size = CGSize(width: page.rect.width * scale, height: page.rect.height * scale)
        let fit = CGRect(x: bounds.midX - size.width / 2, y: bounds.midY - size.height / 2,
                         width: size.width, height: size.height)
        if fit != area { area = fit; clear() }
    }

    public override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        area.contains(point)
    }

    public override var isHidden: Bool { didSet { if isHidden { clear() } } }
    public override var isUserInteractionEnabled: Bool { didSet { if !isUserInteractionEnabled { clear() } } }
    public override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil { clear() }
    }

    /// Discard live and fading input. Subsequent moves cannot resurrect a cancelled gesture.
    @objc public func clear() {
        wake?.invalidate()
        wake = nil
        fading.removeAll()
        cancelContact()
    }

    private func cancelContact() {
        active = nil
        trace = nil
        spot = nil
        hoverPoint = nil
        setNeedsDisplay()
    }

    @objc private func hovered(_ gesture: UIHoverGestureRecognizer) {
        updateHover(gesture.state == .began || gesture.state == .changed ? gesture.location(in: self) : nil)
    }

    func updateHover(_ point: CGPoint?) {
        guard spot == nil else { return }
        if allowsStylusHover, mode != .fading, isUserInteractionEnabled, !isHidden,
           let point, area.contains(point) {
            hoverPoint = point
        } else {
            hoverPoint = nil
        }
        setNeedsDisplay()
    }

    public override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        let pencil = touches.first { $0.type == .pencil }
        guard let touch = pencil ?? touches.first, !stylusOnly || pencil != nil,
              active == nil || (pencil != nil && active?.type != .pencil) else { return }
        active = touch
        begin(touch.preciseLocation(in: self))
    }

    public override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let active, touches.contains(active) else { return }
        for sample in event?.coalescedTouches(for: active) ?? [active] {
            append(sample.preciseLocation(in: self))
        }
    }

    public override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let active, touches.contains(active) else { return }
        touchesMoved(touches, with: event)
        end()
    }

    public override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let active, touches.contains(active) { cancelContact() }
    }

    func begin(_ point: CGPoint) {
        hoverPoint = nil
        spot = point
        trace = mode == .fading ? Trace(point) : nil
        setNeedsDisplay()
    }

    func append(_ point: CGPoint) {
        spot = point
        if let trace {
            if trace.count == 1 && point == trace.start { return }
            if trace.count == 8192 {
                release(trace)
                self.trace = Trace(point)
            } else {
                trace.path.addLine(to: point)
                trace.count += 1
            }
        }
        setNeedsDisplay()
    }

    func end() {
        if let trace { release(trace) }
        cancelContact()
    }

    private func release(_ line: Trace) {
        if fading.count == 12 { fading.removeFirst() }
        line.fadeAt = CACurrentMediaTime() + Double(holdMillis) / 1000
        fading.append(line)
    }

    private func circle(_ point: CGPoint, _ radius: CGFloat, _ tint: UIColor) {
        tint.setFill()
        UIBezierPath(ovalIn: CGRect(x: point.x - radius, y: point.y - radius,
                                   width: radius * 2, height: radius * 2)).fill()
    }

    private func stroke(_ line: Trace, alpha: CGFloat) {
        for outside in [true, false] {
            let tint = outside ? UIColor.white.withAlphaComponent(alpha * 0.73) : color.withAlphaComponent(alpha)
            let width: CGFloat = outside ? 5.5 : 3.5
            if line.count == 1 { circle(line.start, width / 2, tint) }
            else {
                tint.setStroke()
                line.path.lineWidth = width
                line.path.stroke()
            }
        }
    }

    public override func draw(_ rect: CGRect) {
        let now = CACurrentMediaTime()
        UIRectClip(area)
        wake?.invalidate()
        wake = nil
        fading.removeAll { $0.fadeAt + 0.6 <= now }
        for line in fading { stroke(line, alpha: min(1, (line.fadeAt + 0.6 - now) / 0.6)) }
        if let first = fading.map({ $0.fadeAt }).min() {
            let timer = Timer(timeInterval: max(1.0 / 60, first - now), repeats: false) { [weak self] _ in
                MainActor.assumeIsolated { self?.setNeedsDisplay() }
            }
            RunLoop.main.add(timer, forMode: .common)
            wake = timer
        }
        if let trace { stroke(trace, alpha: 1) }
        let spot = self.spot ?? hoverPoint
        if mode == .spotlight, let spot, area.contains(spot) {
            let radius = min(area.width, area.height) * 0.245
            let focus = UIBezierPath(ovalIn: CGRect(x: spot.x - radius, y: spot.y - radius,
                                                   width: radius * 2, height: radius * 2))
            let shade = UIBezierPath(rect: area)
            shade.append(focus)
            shade.usesEvenOddFillRule = true
            UIColor(red: 0.067, green: 0.102, blue: 0.188, alpha: 0.6).setFill()
            shade.fill()
            UIColor.white.withAlphaComponent(0.82).setStroke()
            focus.lineWidth = 1.5
            focus.stroke()
        } else if mode == .laser, let spot {
            circle(spot, 19, color.withAlphaComponent(0.16))
            circle(spot, 11, color.withAlphaComponent(0.36))
            circle(spot, 7, color)
            circle(spot, 3, .white)
        }
    }
}
