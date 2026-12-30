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
    private let cover = CAShapeLayer()
    private var rendered: ReplayFrame?
    // Only strokes preceding the range are safe to show while seeking backwards.
    private var rangePrefix: (key: ReplayFrame.Key, image: UIImage)?
    private var rendering = false
    private var target: ReplayFrame.Key?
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
        current.frame = prefix.frame
        refresh()
    }

    public override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil {
            pause()
            target = nil
            rendered = nil
            rangePrefix = nil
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
        if positionMillis == endMillis { positionMillis = startMillis }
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
        else if isLooping { show(startMillis + (time - startMillis) % (endMillis - startMillis)) }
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
        rangePrefix = nil
        startMillis = fromMillis
        endMillis = toMillis
        stop()
        show(fromMillis)
    }

    public func resetRange() {
        rangePrefix = nil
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

    private func refresh() {
        guard scale > 0, window != nil, durationMillis > 0 else { return }
        let page = snapshot.page.rect
        let limit = min(4096 / max(page.width, page.height), sqrt(2_400_000 / (page.width * page.height)))
        let key = ReplayFrame.Key(count: completedStrokes, scale: min(limit, scale * traitCollection.displayScale))
        target = key
        if rangePrefix?.key.scale != key.scale { rangePrefix = nil }
        if let rendered, rendered.key == key {
            updateMask(rendered)
            return
        }
        // A backward seek must never leave later strokes visible while the worker is busy.
        if let rendered, rendered.key.count > key.count {
            prefix.image = rangePrefix?.image
        }
        current.isHidden = true
        guard !rendering else { return }
        rendering = true
        DispatchQueue.global(qos: .userInitiated).async { [snapshot, weak self] in
            let result = autoreleasepool { ReplayFrame(snapshot: snapshot, key: key) }
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.rendering = false
                guard let target = self.target else { return }
                if key == target {
                    self.rendered = result
                    self.current.image = result.active
                    self.updateMask(result)
                } else { self.refresh() }
            }
        }
    }

    private func updateMask(_ frame: ReplayFrame) {
        if prefix.image !== frame.prefix { prefix.image = frame.prefix }
        if startMillis > 0, rangePrefix == nil, let image = frame.prefix,
           frame.key.count == timeline.completed(startMillis) {
            rangePrefix = (frame.key, image)
        }
        let index = frame.key.count
        guard let reveal = frame.reveal, positionMillis > timeline.start(index) else {
            current.isHidden = true
            return
        }
        let elapsed = positionMillis - timeline.start(index)
        let fraction = Double(elapsed) / Double(timeline.end(index) - timeline.start(index))
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        var transform = CGAffineTransform(scaleX: scale, y: scale)
        if let path = reveal.mask(at: fraction) {
            cover.frame = current.bounds
            cover.path = path.copy(using: &transform)
            current.layer.mask = cover
        } else { current.layer.mask = nil }
        current.isHidden = false
        CATransaction.commit()
    }
}
