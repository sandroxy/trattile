import PencilKit

private final class WritingSurface: PKCanvasView {
    // The editor owns history. Keep native editing separate from the responder chain.
    override var undoManager: UndoManager? { nil }
}

@MainActor private final class PenEvents: NSObject, PKCanvasViewDelegate {
    weak var editor: InkCanvas?

    func canvasViewDidBeginUsingTool(_ canvasView: PKCanvasView) {
        editor?.penBegan()
    }

    func canvasViewDidEndUsingTool(_ canvasView: PKCanvasView) {
        editor?.penEnded(cancelled: canvasView.drawingGestureRecognizer.state == .cancelled)
    }

    func canvasViewDrawingDidChange(_ canvasView: PKCanvasView) {
        editor?.drawingChanged(canvasView.drawing)
    }
}

/// A transparent, aspect-fit editor for one page. Mount a new editor for each working copy.
@MainActor public final class InkCanvas: UIView {
    public typealias Completion = (Result<InkSnapshot, InkFailure>) -> Void

    private let surface = WritingSurface()
    private let eraser = StrokeEraser()
    private var history: InkHistory
    private let events = PenEvents()
    private var observed: PKDrawing?
    private var released = 0
    private var contact = false
    private var interrupted = false
    private var cancelling = false
    private var waiting: (edit: Edit, completion: Completion)?
    private var timeout: DispatchWorkItem?
    private enum Edit { case finish, undo, redo, clear }

    public var tool: InkTool = try! InkTool() { didSet { configureInput() } }
    public var stylusOnly = false { didSet { configureInput() } }
    public var onStateChange: ((InkState) -> Void)?

    /// Last confirmed version. Use finish for delivery.
    public var committed: InkSnapshot { history.snapshot }
    public var state: InkState {
        InkState(revision: committed.revision, strokeCount: committed.strokeCount,
                 isDrawing: contact || eraser.isDrawing, isSettling: released > 0,
                 canUndo: history.canUndo, canRedo: history.canRedo, interrupted: interrupted)
    }

    public convenience init(page: InkPage) { self.init(initial: InkSnapshot(page: page)) }

    public init(initial: InkSnapshot) {
        history = InkHistory(initial)
        super.init(frame: .zero)
        isOpaque = false
        clipsToBounds = true
        surface.isOpaque = false
        surface.backgroundColor = .clear
        surface.overrideUserInterfaceStyle = .light
        surface.isScrollEnabled = false
        surface.bounces = false
        surface.contentInsetAdjustmentBehavior = .never
        surface.drawing = initial.drawing
        if #available(iOS 17.0, *) { surface.maximumSupportedContentVersion = .version1 }
        events.editor = self
        surface.delegate = events
        surface.drawingGestureRecognizer.addTarget(self, action: #selector(gestureChanged))
        eraser.onBegin = { [weak self] in self?.notify() }
        eraser.onEnd = { [weak self] path in self?.erase(path) }
        addSubview(surface)
        addSubview(eraser)
        configureInput()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    public override func layoutSubviews() {
        super.layoutSubviews()
        let page = committed.page.rect
        guard !bounds.isEmpty else { return }
        let scale = min(bounds.width / page.width, bounds.height / page.height)
        for view in [surface as UIView, eraser] {
            view.bounds = page
            view.center = CGPoint(x: bounds.midX, y: bounds.midY)
            view.transform = CGAffineTransform(scaleX: scale, y: scale)
        }
        surface.contentSize = page.size
    }

    public override func willMove(toWindow newWindow: UIWindow?) {
        if newWindow == nil && window != nil {
            cancelInput()
            if released != 0 { fail() }
        }
        super.willMove(toWindow: newWindow)
    }

    /// Ignore touches outside the page, leaving other controls and scroll views accessible.
    public override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        guard super.point(inside: point, with: event), !interrupted, waiting == nil else { return false }
        return surface.frame.contains(point)
    }

    private func configureInput() {
        guard !contact, !eraser.isDrawing else { return }
        let canWrite = waiting == nil && !interrupted
        surface.isUserInteractionEnabled = canWrite && !tool.isEraser
        surface.drawingPolicy = stylusOnly ? .pencilOnly : .anyInput
        if !tool.isEraser { surface.tool = tool.pen }
        eraser.isUserInteractionEnabled = canWrite && tool.isEraser && released == 0
        eraser.diameter = tool.width
        eraser.stylusOnly = stylusOnly
    }

    func penBegan() {
        guard !interrupted, !contact else { return }
        contact = true
        notify()
    }

    func penEnded(cancelled: Bool) {
        guard contact else { return }
        contact = false
        if cancelled || cancelling {
            // There can be a drawing notification before a cancelled gesture ends.
            if released == 0, observed != nil {
                observed = nil
                surface.drawing = committed.drawing
            }
        } else {
            released += 1
        }
        reconcile()
    }

    func drawingChanged(_ drawing: PKDrawing) {
        guard !interrupted else { return }
        let extra = drawing.strokes.count - committed.strokeCount
        guard extra > 0 else { return } // Initial load and application-initiated edits.
        guard contact || released > 0 else {
            // A late notification after cancellation cannot become the next gesture's ink.
            surface.drawing = committed.drawing
            return
        }
        guard extra <= released + (contact ? 1 : 0) else {
            fail()
            return
        }
        observed = drawing
        reconcile()
    }

    @objc private func gestureChanged(_ recognizer: UIGestureRecognizer) {
        if recognizer.state == .cancelled { penEnded(cancelled: true) }
    }

    // Confirm only pen appends seen in drawingDidChange. Tool-end and the drawing
    // notification may arrive in either order. A single notification may cover several pens.
    private func reconcile() {
        if released > 0, let drawing = observed {
            let strokes = drawing.strokes
            var count = committed.strokeCount
            while released > 0 && count < strokes.count {
                count += 1
                released -= 1
                history.replace(PKDrawing(strokes: Array(strokes.prefix(count))))
            }
            if count == strokes.count { observed = nil }
        }
        settle()
    }

    /// Discard only the current contact. Already released strokes are still awaited.
    public func cancelInput() {
        eraser.cancel()
        guard contact else { return }
        cancelling = true
        surface.drawingGestureRecognizer.isEnabled = false
        surface.drawingGestureRecognizer.isEnabled = true
        penEnded(cancelled: true)
        cancelling = false
    }

    /// Completes once on the main thread. May call the closure synchronously.
    public func finish(_ completion: @escaping Completion) { request(.finish, completion) }
    public func undo(_ completion: @escaping Completion) { request(.undo, completion) }
    public func redo(_ completion: @escaping Completion) { request(.redo, completion) }
    public func clear(_ completion: @escaping Completion) {
        cancelInput()
        request(.clear, completion)
    }

    private func erase(_ path: CGPath?) {
        if let path {
            let kept = committed.drawing.strokes.filter { !StrokeEraser.hits($0, sweep: path, diameter: eraser.diameter) }
            if kept.count < committed.strokeCount {
                history.replace(PKDrawing(strokes: kept))
                surface.drawing = committed.drawing
            }
        }
        configureInput()
        notify()
    }

    private func request(_ edit: Edit, _ completion: @escaping Completion) {
        guard !interrupted else { return completion(.failure(.interrupted)) }
        guard !contact, !eraser.isDrawing else { return completion(.failure(.activeInput)) }
        guard waiting == nil else { return completion(.failure(.busy)) }
        waiting = (edit, completion)
        if released > 0 {
            let deadline = DispatchWorkItem { [weak self] in self?.fail() }
            timeout = deadline
            DispatchQueue.main.asyncAfter(deadline: .now() + 3, execute: deadline)
        }
        settle()
    }

    private func settle() {
        guard !contact, released == 0, let request = waiting else {
            configureInput()
            notify()
            return
        }
        timeout?.cancel()
        timeout = nil
        waiting = nil
        let before = committed.revision
        switch request.edit {
        case .finish: break
        case .undo: history.undo()
        case .redo: history.redo()
        case .clear:
            if committed.strokeCount > 0 { history.replace(PKDrawing()) }
        }
        let snapshot = committed
        if snapshot.revision != before { surface.drawing = snapshot.drawing }
        configureInput()
        notify()
        request.completion(.success(snapshot))
    }

    private func fail() {
        interrupted = true
        contact = false
        observed = nil
        released = 0
        timeout?.cancel()
        timeout = nil
        let request = waiting
        waiting = nil
        configureInput()
        notify()
        request?.completion(.failure(.interrupted))
    }

    private func notify() { onStateChange?(state) }
}
