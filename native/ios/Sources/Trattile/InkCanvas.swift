import PencilKit

private final class WritingSurface: PKCanvasView {
    // The editor owns history. Keep native editing separate from the responder chain.
    override var undoManager: UndoManager? { nil }
}

@MainActor private final class PenEvents: NSObject, PKCanvasViewDelegate {
    weak var editor: InkCanvas?

    func canvasViewDidBeginUsingTool(_ canvasView: PKCanvasView) {
        guard editor?.owns(canvasView) == true else { return }
        editor?.penBegan()
    }

    func canvasViewDidEndUsingTool(_ canvasView: PKCanvasView) {
        guard editor?.owns(canvasView) == true else { return }
        let state = canvasView.drawingGestureRecognizer.state
        editor?.penEnded(cancelled: state == .cancelled || state == .failed)
    }

    func canvasViewDrawingDidChange(_ canvasView: PKCanvasView) {
        guard editor?.owns(canvasView) == true else { return }
        editor?.drawingChanged(canvasView.drawing)
    }
}

/// A transparent, aspect-fit editor for one page. Mount a new editor for each working copy.
@MainActor public final class InkCanvas: UIView {
    public typealias Completion = (Result<InkSnapshot, InkFailure>) -> Void

    private var surface = WritingSurface()
    private var editingExisting = false
    private var applying = false
    private var history: InkHistory
    private let events = PenEvents()
    private var observed: PKDrawing?
    private var released = 0
    private var lastEndMayCancel = false
    private var contact = false
    private var interrupted = false
    private var cancelling = false
    private var waiting: (edit: Edit, completion: Completion)?
    private var timeout: DispatchWorkItem?
    private enum Edit { case finish, undo, redo, clear }

    public var tool: InkTool = try! InkTool() { didSet { inputNeedsUpdate = true; configureInput() } }
    public var stylusOnly = false { didSet { inputNeedsUpdate = true; configureInput() } }
    private var inputNeedsUpdate = true
    public var onStateChange: ((InkState) -> Void)?
    var acceptsCommands: Bool { !interrupted && waiting == nil && !contact }

    /// Last confirmed version. Use finish for delivery.
    public var committed: InkSnapshot { history.snapshot }
    public var state: InkState {
        InkState(revision: committed.revision, strokeCount: committed.strokeCount,
                 isDrawing: contact, isSettling: released > 0,
                 canUndo: history.canUndo, canRedo: history.canRedo, interrupted: interrupted)
    }

    public convenience init(page: InkPage) { self.init(initial: InkSnapshot(page: page)) }

    public init(initial: InkSnapshot) {
        history = InkHistory(initial)
        super.init(frame: .zero)
        isOpaque = false
        clipsToBounds = true
        events.editor = self
        installSurface()
    }

    fileprivate func owns(_ view: PKCanvasView) -> Bool { view === surface }

    private func installSurface() {
        surface.isOpaque = false
        surface.backgroundColor = .clear
        surface.overrideUserInterfaceStyle = .light
        surface.isScrollEnabled = false
        surface.bounces = false
        surface.contentInsetAdjustmentBehavior = .never
        if #available(iOS 17.0, *) { surface.maximumSupportedContentVersion = InkBrush.version }
        surface.drawing = committed.drawing
        surface.delegate = events
        surface.drawingGestureRecognizer.addTarget(self, action: #selector(gestureChanged))
        addSubview(surface)
        inputNeedsUpdate = true
        configureInput()
        setNeedsLayout()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    public override func layoutSubviews() {
        super.layoutSubviews()
        let page = committed.page.rect
        guard !bounds.isEmpty else { return }
        let scale = min(bounds.width / page.width, bounds.height / page.height)
        surface.bounds = page
        surface.center = CGPoint(x: bounds.midX, y: bounds.midY)
        surface.transform = CGAffineTransform(scaleX: scale, y: scale)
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
        guard !inputNeedsUpdate else { return false }
        return surface.frame.contains(point)
    }

    private func configureInput() {
        // Let PencilKit receive final pressure updates. Hit testing blocks new contacts
        // during a command without disabling the recognizer or reassigning its tool.
        guard inputNeedsUpdate, !contact, released == 0 else { return }
        inputNeedsUpdate = false
        surface.isUserInteractionEnabled = !interrupted
        surface.drawingPolicy = stylusOnly ? .pencilOnly : .anyInput
        editingExisting = tool.brush == nil
        surface.tool = tool.native
    }

    private func display(_ drawing: PKDrawing) {
        applying = true
        surface.drawing = drawing
        applying = false
    }

    func penBegan() {
        guard !interrupted, !contact else { return }
        lastEndMayCancel = false
        contact = true
        notify()
    }

    func penEnded(cancelled: Bool) {
        guard contact else { return }
        contact = false
        if editingExisting {
            // Native erasers and selections may change an existing stroke without appending one.
            // Empty sweeps are no-ops. Never wait for a phantom pen-pressure update.
            let edited = observed ?? surface.drawing
            observed = nil
            if cancelled || cancelling {
                display(committed.drawing)
            } else if edited != committed.drawing {
                history.replace(edited)
            }
            settle()
            return
        }
        lastEndMayCancel = !cancelled && !cancelling
        if cancelled || cancelling {
            // There can be a drawing notification before a cancelled gesture ends.
            if released == 0, observed != nil {
                observed = nil
                display(committed.drawing)
            }
        } else {
            released += 1
        }
        reconcile()
    }

    func drawingChanged(_ drawing: PKDrawing) {
        guard !interrupted, !applying else { return }
        if editingExisting {
            if contact {
                observed = drawing
            } else if drawing != committed.drawing, drawing == surface.drawing {
                // PencilKit can publish a completed mask or selection menu command after tool end.
                history.replace(drawing)
                notify()
            }
            return
        }
        let extra = drawing.strokes.count - committed.strokeCount
        guard extra > 0 else { return } // Initial load and application-initiated edits.
        guard contact || released > 0 else {
            // A late notification after cancellation cannot become the next gesture's ink.
            display(committed.drawing)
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
        guard recognizer === surface.drawingGestureRecognizer else { return }
        if recognizer.state == .cancelled || recognizer.state == .failed { gestureCancelled() }
    }

    func gestureCancelled() {
        // The tool delegate can run before the recognizer reports cancellation.
        // Revoke just this unconfirmed end, never an earlier released stroke.
        if contact {
            penEnded(cancelled: true)
        } else if lastEndMayCancel, released > 0 {
            lastEndMayCancel = false
            released -= 1
            reconcile()
        }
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

    private func request(_ edit: Edit, _ completion: @escaping Completion) {
        guard !interrupted else { return completion(.failure(.interrupted)) }
        guard !contact else { return completion(.failure(.activeInput)) }
        guard waiting == nil else { return completion(.failure(.busy)) }
        waiting = (edit, completion)
        if released > 0 {
            let deadline = DispatchWorkItem { [weak self] in self?.confirmationExpired() }
            timeout = deadline
            // An explicit clear may discard a contact. Other edits require confirmation.
            let grace: TimeInterval = edit == .clear ? 0.4 : 3
            DispatchQueue.main.asyncAfter(deadline: .now() + grace, execute: deadline)
        }
        settle()
    }

    private func confirmationExpired() {
        guard let request = waiting, released > 0 else { return }
        timeout = nil
        // An end without a corresponding change can be a rejected touch. Retire
        // its input source so a late callback cannot append to a new drawing.
        surface.delegate = nil
        surface.drawingGestureRecognizer.removeTarget(self, action: #selector(gestureChanged))
        surface.removeFromSuperview()
        surface = WritingSurface()
        observed = nil
        released = 0
        lastEndMayCancel = false
        installSurface()
        if request.edit == .clear {
            settle()
        } else {
            waiting = nil
            notify()
            request.completion(.failure(.interrupted))
        }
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
        if snapshot.revision != before { display(snapshot.drawing) }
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
