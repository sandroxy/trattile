import PencilKit

@MainActor private final class ReplayTick: NSObject {
    weak var owner: InkReplay?
    @objc func fire(_ link: CADisplayLink) {
        guard let owner else { link.invalidate(); return }
        owner.tick()
    }
}

/// Read-only, aspect-fit replay of one confirmed snapshot. All times are milliseconds.
/// Seeking, stepping and changing range pause playback. Install the view before calling play.
@MainActor public final class InkReplay: UIView {
    public let snapshot: InkSnapshot
    public var durationMillis: Int { timeline.duration }
    public private(set) var positionMillis = 0
    public private(set) var startMillis = 0
    public private(set) var endMillis: Int
    public private(set) var completedStrokes = 0
    public var isPlaying: Bool { link != nil }
    public var isLooping = false
    public private(set) var speed = 1.0
    /// Main thread notifications. Use a weak capture for owners of this view.
    public var onChange: (() -> Void)?

    private let timeline: InkTimeline
    private var originTime: TimeInterval = 0
    private var originPosition = 0
    private var link: CADisplayLink?
    private let prefix = UIImageView()
    private let current = UIImageView()
    private var rendered: ReplayFrame?
    // A loop can begin halfway through a stroke.
    private var rangeStart: ReplayFrame?
    private var rendering = false
    private var target: ReplayFrame.Key?
    private var generation = 0
    private var scale: CGFloat = 0

    public init(snapshot: InkSnapshot) {
        self.snapshot = snapshot
        timeline = InkTimeline(snapshot)
        endMillis = timeline.duration
        super.init(frame: .zero)
        isUserInteractionEnabled = false
        isOpaque = false
        addSubview(prefix)
        addSubview(current)
        NotificationCenter.default.addObserver(self, selector: #selector(pause),
                                               name: UIApplication.willResignActiveNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(sceneLeaving),
                                               name: UIScene.willDeactivateNotification, object: nil)
    }

    @objc private func sceneLeaving(_ event: Notification) {
        if let scene = event.object as? UIWindowScene, scene === window?.windowScene { pause() }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    public override func layoutSubviews() {
        super.layoutSubviews()
        let page = snapshot.page.rect
        scale = min(bounds.width / page.width, bounds.height / page.height)
        let size = CGSize(width: scale * page.width, height: scale * page.height)
        prefix.frame = CGRect(x: bounds.midX - size.width / 2, y: bounds.midY - size.height / 2,
                              width: size.width, height: size.height)
        if let rendered, rendered.active != nil { layoutActive(rendered) }
        refresh()
    }

    public override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil {
            pause()
            generation &+= 1
            target = nil
            rendered = nil
            rangeStart = nil
            prefix.image = nil
            current.image = nil
        } else { setNeedsLayout() }
    }

    public override var isHidden: Bool { didSet { if isHidden { pause() } } }

    private func anchor() {
        originTime = CACurrentMediaTime()
        originPosition = positionMillis
    }

    public func setSpeed(_ value: Double) throws {
        guard (0.25...4.0).contains(value) else { throw InkFailure.invalidConfiguration }
        guard speed != value else { return }
        speed = value
        anchor()
        onChange?()
    }

    /// Returns false for empty ink or a detached or hidden view. Restarts at the range end.
    @discardableResult public func play() -> Bool {
        if isPlaying { return true }
        guard durationMillis > 0, window != nil, !isHidden else { return false }
        if positionMillis == endMillis { rewind() }
        anchor()
        let tick = ReplayTick()
        tick.owner = self
        let display = CADisplayLink(target: tick, selector: #selector(ReplayTick.fire))
        link = display
        display.add(to: .main, forMode: .common)
        show(positionMillis)
        return true
    }

    fileprivate func tick() {
        var ancestor: UIView? = self
        while let view = ancestor {
            if view.isHidden { pause(); return }
            ancestor = view.superview
        }
        advance(originPosition + Int((CACurrentMediaTime() - originTime) * 1000 * speed))
    }

    func advance(_ time: Int) {
        guard isPlaying else { return }
        if time < endMillis { show(time) }
        else if isLooping {
            rewind()
            show(startMillis + (time - startMillis) % (endMillis - startMillis))
        }
        else { stop(); show(endMillis) }
    }

    private func stop() {
        link?.invalidate()
        link = nil
    }

    @objc public func pause() {
        if isPlaying {
            stop()
            onChange?()
        }
    }

    public func seek(toMillis millis: Int) throws {
        guard (startMillis...endMillis).contains(millis) else { throw InkFailure.invalidConfiguration }
        stop()
        show(millis)
    }

    public func stepForward() {
        stop()
        show(min(endMillis, timeline.next(positionMillis)))
    }

    public func stepBackward() {
        stop()
        show(max(startMillis, timeline.previous(positionMillis)))
    }

    /// Select a nonempty interval and rewind to its start. Earlier strokes remain visible.
    public func setRange(fromMillis: Int, toMillis: Int) throws {
        guard fromMillis >= 0, fromMillis < toMillis, toMillis <= durationMillis else {
            throw InkFailure.invalidConfiguration
        }
        rangeStart = nil
        startMillis = fromMillis
        endMillis = toMillis
        stop()
        show(fromMillis)
    }

    public func resetRange() {
        rangeStart = nil
        startMillis = 0
        endMillis = durationMillis
        stop()
        show(positionMillis)
    }

    private func show(_ position: Int) {
        positionMillis = position
        completedStrokes = timeline.completed(position)
        refresh()
        onChange?()
    }

    private func key(at position: Int, scale: CGFloat) -> ReplayFrame.Key {
        let count = timeline.completed(position)
        var key = ReplayFrame.Key(count: count, scale: scale)
        let start = timeline.start(count)
        if position > start, position < durationMillis {
            key.fraction = Double(position - start) / Double(timeline.end(count) - start)
        }
        return key
    }

    private func rewind() {
        generation &+= 1
        positionMillis = startMillis
        if let rangeStart { present(rangeStart) }
        else if startMillis == 0 { present(nil) }
    }

    private func refresh() {
        guard scale > 0, window != nil, durationMillis > 0 else { return }
        let page = snapshot.page.rect
        let limit = min(4096 / max(page.width, page.height), sqrt(2_400_000 / (page.width * page.height)))
        let resolution = min(limit, scale * traitCollection.displayScale)
        let desired = key(at: positionMillis, scale: resolution)
        let start = key(at: startMillis, scale: resolution)
        target = desired
        if rangeStart?.key != start { rangeStart = nil }
        if desired.count == 0, desired.fraction == 0 {
            present(nil)
            return
        }
        if startMillis > 0, rendered?.key == start { rangeStart = rendered }
        if desired == start, let rangeStart { present(rangeStart) }
        guard rendered?.key != desired, !rendering else { return }

        // Keep the last complete composite until the replacement is ready. Never clear
        // one layer first, even when scrubbing backwards or changing display scale.
        let cacheStart = startMillis > 0 && rangeStart == nil && (start.count > 0 || start.fraction > 0)
        let request = cacheStart ? start : desired
        let previous = rendered
        let token = generation
        rendering = true
        DispatchQueue.global(qos: .userInitiated).async { [weak self, snapshot] in
            let frame = autoreleasepool { ReplayFrame(snapshot: snapshot, key: request, reusing: previous) }
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.rendering = false
                guard let target = self.target else { return }
                if self.startMillis > 0, request == self.key(at: self.startMillis, scale: target.scale) {
                    self.rangeStart = frame
                }
                // While playing, a newer tick may already be waiting for the same
                // stroke. Accept forward progress without starving a slower renderer.
                let progressing = self.isPlaying && request.sharesPrefix(with: target)
                    && request.fraction < target.fraction
                    && (self.rendered?.key != target)
                if token == self.generation, request == target || progressing {
                    self.present(frame)
                }
                if request != target || token != self.generation { self.refresh() }
            }
        }
    }

    private func layoutActive(_ frame: ReplayFrame) {
        current.frame = frame.activeRect.applying(CGAffineTransform(scaleX: scale, y: scale))
            .offsetBy(dx: prefix.frame.minX, dy: prefix.frame.minY)
    }

    private func present(_ frame: ReplayFrame?) {
        rendered = frame
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if prefix.image !== frame?.prefix { prefix.image = frame?.prefix }
        current.image = frame?.active
        if let frame, frame.active != nil { layoutActive(frame) }
        current.isHidden = frame?.active == nil
        CATransaction.commit()
    }
}
