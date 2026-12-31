import PencilKit

/// Forward responder-chain undo and redo to the same bounded history as the host buttons.
private final class HistoryBridge: UndoManager {
    var backward: (() -> Void)?
    var forward: (() -> Void)?
    var allowed = (undo: false, redo: false)
    override var canUndo: Bool { allowed.undo }
    override var canRedo: Bool { allowed.redo }
    override func undo() { if canUndo { backward?() } }
    override func redo() { if canRedo { forward?() } }
}

/// Track the contact through UIKit cancellation, without competing for the drawing gesture.
final class DrawingContact: UIGestureRecognizer {
    private weak var direct: UITouch?

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        observe(touches)
        state = .failed
    }

    func observe(_ touches: Set<UITouch>) {
        // Pencil arrival can precede the tool-end callback for a rejected palm.
        // Keep the original direct contact until that callback consumes it.
        guard let touch = touches.first(where: { $0.type == .direct && $0.phase == .began }) else { return }
        direct = touches.count == 1 ? touch : nil
    }

    func consumeCancellation() -> Bool {
        defer { direct = nil }
        return direct?.phase == .cancelled
    }
}

private final class WritingSurface: PKCanvasView {
    let inputContact = DrawingContact(target: nil, action: nil)
    let bridge = HistoryBridge()
    override var undoManager: UndoManager? { bridge }
}

@MainActor private final class PenEvents: NSObject, PKCanvasViewDelegate {
    weak var editor: InkCanvas?

    func canvasViewDidBeginUsingTool(_ canvasView: PKCanvasView) {
        guard editor?.owns(canvasView) == true else { return }
        editor?.penBegan()
    }

    func canvasViewDidEndUsingTool(_ canvasView: PKCanvasView) {
        guard let surface = canvasView as? WritingSurface, editor?.owns(surface) == true else { return }
        editor?.penEnded(surface.drawingGestureRecognizer.state,
                         directTouchCancelled: surface.inputContact.consumeCancellation())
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
    private let shapes = GuideSurface(frame: .zero)
    private(set) lazy var systemTools = SystemTools(editor: self)
    private var nativeTool: (any PKTool)?
    private var fromPicker = false
    weak var shortcuts: PencilPalette?
    private var editingExisting = false
    private var applying = false
    private var history: InkHistory
    private var previewSource: HistorySlider?
    private let events = PenEvents()
    private var observed: PKDrawing?
    private var released = 0
    private var lastEndMayCancel = false
    private var contact = false
    private var interrupted = false
    private var cancelling = false
    private var waiting: (edit: Edit, completion: Completion)?
    private var timeout: DispatchWorkItem?
    private var confirmationDeadline: DispatchTime?
    public enum Edit: String { case finish, undo, redo, clear }

    /// A single session-local event for troubleshooting. No coordinates, timings or drawing data.
    public struct InputIssue {
        public enum Cause: String { case confirmationTimeout, detachedBeforeConfirmation, unexpectedAppend }
        public let cause: Cause
        public let edit: Edit?
        public let pendingCount: Int
    }
    public private(set) var lastInputIssue: InputIssue?

    public var tool: InkTool = try! InkTool() {
        didSet {
            if !fromPicker { nativeTool = nil }
            shortcuts?.synchronize(tool)
            inputNeedsUpdate = true
            configureInput()
            if oldValue != tool { onToolChange?(tool) }
        }
    }
    /// Enable the unrestricted system picker only for a visible editor that may own focus.
    public var showsSystemTools = false {
        didSet {
            guard oldValue != showsSystemTools else { return }
            shortcuts?.setSystemActive(showsSystemTools)
            inputNeedsUpdate = true
            configureInput()
        }
    }
    public var onToolChange: ((InkTool) -> Void)?
    public var onToolsFrameChange: (() -> Void)?
    public func toolsFrame(in view: UIView) -> CGRect { systemTools.obscuredFrame(in: view) }

    func chooseNativeTool(_ selected: InkTool, native: any PKTool) {
        nativeTool = native
        fromPicker = true
        tool = selected
        fromPicker = false
    }

    public var stylusOnly = false { didSet { inputNeedsUpdate = true; configureInput() } }
    private var inputNeedsUpdate = true
    public var onStateChange: ((InkState) -> Void)?
    var acceptsCommands: Bool { previewSource == nil && !interrupted && waiting == nil && !contact && !shapes.isDrawing }

    /// Last confirmed version. Use finish for delivery.
    public var committed: InkSnapshot { history.snapshot }
    public var state: InkState {
        InkState(revision: committed.revision, strokeCount: committed.strokeCount,
                 isDrawing: contact || shapes.isDrawing, isSettling: released > 0,
                 canUndo: history.canUndo, canRedo: history.canRedo, interrupted: interrupted)
    }

    public convenience init(page: InkPage) { self.init(initial: InkSnapshot(page: page)) }

    public init(initial: InkSnapshot) {
        history = InkHistory(initial)
        super.init(frame: .zero)
        isOpaque = false
        clipsToBounds = true
        events.editor = self
        shapes.editor = self
        addSubview(shapes)
        installSurface()
    }

    fileprivate func owns(_ view: PKCanvasView) -> Bool { view === surface }

    private func installSurface() {
        surface.inputContact.allowedTouchTypes = [NSNumber(value: UITouch.TouchType.direct.rawValue)]
        surface.inputContact.delaysTouchesEnded = false
        surface.inputContact.cancelsTouchesInView = false
        surface.addGestureRecognizer(surface.inputContact)
        surface.bridge.disableUndoRegistration()
        surface.bridge.backward = { [weak self] in self?.undo { _ in } }
        surface.bridge.forward = { [weak self] in self?.redo { _ in } }
        surface.isOpaque = false
        surface.backgroundColor = .clear
        surface.overrideUserInterfaceStyle = .light
        surface.isScrollEnabled = true
        surface.alwaysBounceVertical = false
        surface.alwaysBounceHorizontal = false
        surface.bouncesZoom = false
        surface.bounces = false
        surface.contentInsetAdjustmentBehavior = .never
        if #available(iOS 17.0, *) { surface.maximumSupportedContentVersion = InkBrush.version }
        display(committed.drawing)
        surface.delegate = events
        surface.drawingGestureRecognizer.addTarget(self, action: #selector(gestureChanged))
        insertSubview(surface, belowSubview: shapes)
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
        // Native zoom keeps lasso hit testing, handles and the ruler in view coordinates.
        let size = CGSize(width: page.width * scale, height: page.height * scale)
        surface.bounds.size = size
        surface.center = CGPoint(x: bounds.midX, y: bounds.midY)
        if surface.zoomScale != scale {
            surface.minimumZoomScale = min(scale, surface.minimumZoomScale)
            surface.maximumZoomScale = max(scale, surface.maximumZoomScale)
            surface.zoomScale = scale
            surface.minimumZoomScale = scale
            surface.maximumZoomScale = scale
        }
        surface.contentSize = size
        surface.contentOffset = .zero
        shapes.bounds = page
        shapes.center = surface.center
        shapes.transform = CGAffineTransform(scaleX: scale, y: scale)
    }

    public override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil && showsSystemTools {
            inputNeedsUpdate = true
            configureInput()
        }
    }

    public override func willMove(toWindow newWindow: UIWindow?) {
        if newWindow == nil && window != nil {
            cancelInput()
            systemTools.detach()
            if released != 0 { fail(.detachedBeforeConfirmation) }
        }
        super.willMove(toWindow: newWindow)
    }

    /// Ignore touches outside the page, leaving other controls and scroll views accessible.
    public override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        guard super.point(inside: point, with: event), !interrupted, waiting == nil, previewSource == nil else { return false }
        guard !inputNeedsUpdate else { return false }
        return surface.frame.contains(point)
    }

    private func configureInput() {
        // Let PencilKit receive final pressure updates. Hit testing blocks new contacts
        // during a command without disabling the recognizer or reassigning its tool.
        guard inputNeedsUpdate, !contact, !shapes.isDrawing, released == 0 else { return }
        inputNeedsUpdate = false
        surface.isUserInteractionEnabled = !interrupted
        surface.drawingPolicy = stylusOnly ? .pencilOnly : .anyInput
        editingExisting = tool.brush == nil
        shapes.isHidden = tool.guide == nil
        surface.tool = nativeTool ?? tool.native
        systemTools.synchronize(surface)
    }

    func guideBegan() { notify() }

    func guideEnded(_ stroke: PKStroke?) {
        if let stroke, !interrupted {
            history.replace(PKDrawing(strokes: committed.drawing.strokes + [stroke]))
            display(committed.drawing)
        }
        configureInput()
        notify()
    }

    private func display(_ drawing: PKDrawing) {
        applying = true
        // A restored drawing can still carry PencilKit's discarded erasure history.
        // Start a fresh native drawing from the exact strokes, including masks and transforms.
        surface.drawing = PKDrawing(strokes: drawing.strokes)
        applying = false
    }

    private func matchesCommitted(_ drawing: PKDrawing) -> Bool {
        let previous = committed.drawing
        // Drawing equality includes native edit metadata. An empty eraser pass can
        // change it without touching any stroke and must not consume redo.
        return drawing == previous || drawing.strokes.elementsEqual(previous.strokes) { a, b in
            if (a as PKStrokeReference) === (b as PKStrokeReference) { return true }
            // A new drawing can wrap the same immutable samples in new strokes.
            guard (a.path as PKStrokePathReference) === (b.path as PKStrokePathReference),
                  a.transform == b.transform, a.ink.inkType == b.ink.inkType, a.ink.color == b.ink.color,
                  a.mask?.cgPath == b.mask?.cgPath, a.mask?.usesEvenOddFillRule == b.mask?.usesEvenOddFillRule
            else { return false }
            if #available(iOS 16, *), a.randomSeed != b.randomSeed { return false }
            #if compiler(>=6.4)
            if #available(iOS 27, *), a.renderGroupID != b.renderGroupID || a.renderState != b.renderState { return false }
            #endif
            return true
        }
    }

    func penBegan() {
        guard !interrupted, !contact, shapes.isHidden else { return }
        lastEndMayCancel = false
        if waiting == nil {
            timeout?.cancel()
            timeout = nil
        }
        contact = true
        notify()
    }

    func penEnded(_ state: UIGestureRecognizer.State, directTouchCancelled: Bool = false) {
        guard contact else { return }
        // A rejected palm can end tool use while drawing is still .possible.
        // Neither that state alone nor an unchanged canvas proves cancellation.
        let rejected = state == .possible && directTouchCancelled && !editingExisting
            && observed == nil && surface.drawing.strokes.count == committed.strokeCount
        let cancelled = state == .cancelled || state == .failed || rejected
        contact = false
        if editingExisting {
            // Native erasers and selections may change an existing stroke without appending one.
            // Empty sweeps are no-ops. Never wait for a phantom pen-pressure update.
            let edited = observed ?? surface.drawing
            observed = nil
            if cancelled || cancelling {
                if !matchesCommitted(edited) { display(committed.drawing) }
            } else if !matchesCommitted(edited) {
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
            confirmationDeadline = .now() + 3
        }
        reconcile()
    }

    func drawingChanged(_ drawing: PKDrawing) {
        guard !interrupted, !applying, previewSource == nil else { return }
        if editingExisting {
            if contact {
                observed = drawing
            } else if drawing == surface.drawing, !matchesCommitted(drawing) {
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
            fail(.unexpectedAppend)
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
            penEnded(.cancelled)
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
                history.replace(count == strokes.count ? drawing : PKDrawing(strokes: Array(strokes.prefix(count))))
            }
            if count == strokes.count { observed = nil }
        }
        settle()
    }

    /// Long-press an existing Undo or Redo control and slide horizontally through the editor history.
    public func enableHistorySlider(on control: UIControl) {
        for slider in control.gestureRecognizers?.compactMap({ $0 as? HistorySlider }) ?? [] {
            slider.cancelPreview()
            control.removeGestureRecognizer(slider)
        }
        control.addGestureRecognizer(HistorySlider(editor: self))
    }

    func beginPreview(_ source: HistorySlider) -> ClosedRange<Int>? {
        guard acceptsCommands, released == 0, history.canUndo || history.canRedo else { return nil }
        previewSource = source
        return history.offsets
    }

    func preview(_ source: HistorySlider, offset: Int) {
        guard previewSource === source else { return }
        display(history.preview(offset))
    }

    func endPreview(_ source: HistorySlider, offset: Int) {
        guard previewSource === source else { return }
        history.seek(offset)
        display(committed.drawing)
        previewSource = nil
        configureInput()
        notify()
    }

    /// Discard only the current contact. Already released strokes are still awaited.
    public func cancelInput() {
        previewSource?.cancelPreview()
        shapes.cancel()
        guard contact else { return }
        cancelling = true
        surface.drawingGestureRecognizer.isEnabled = false
        surface.drawingGestureRecognizer.isEnabled = true
        penEnded(.cancelled)
        cancelling = false
    }

    /// Completes once on the main thread. May call the closure synchronously.
    public func finish(_ completion: @escaping Completion) { request(.finish, completion) }
    public func undo(_ completion: @escaping Completion) { request(.undo, completion) }
    public func redo(_ completion: @escaping Completion) { request(.redo, completion) }
    public func clear(_ completion: @escaping Completion) {
        guard previewSource == nil else { return completion(.failure(.busy)) }
        cancelInput()
        request(.clear, completion)
    }

    private func request(_ edit: Edit, _ completion: @escaping Completion) {
        guard !interrupted else { return completion(.failure(.interrupted)) }
        guard !contact, !shapes.isDrawing else { return completion(.failure(.activeInput)) }
        guard waiting == nil, previewSource == nil else { return completion(.failure(.busy)) }
        waiting = (edit, completion)
        if edit == .clear, released > 0 {
            // Only an explicit clear can shorten an active confirmation window.
            timeout?.cancel()
            timeout = nil
            confirmationDeadline = min(confirmationDeadline ?? .distantFuture, .now() + 0.4)
        }
        settle()
    }

    private func confirmationExpired() {
        timeout = nil
        guard released > 0, !contact, !shapes.isDrawing, !interrupted else { return }
        // An unmatched tool end can be a rejected contact. Only retire it while
        // idle if the native canvas still exactly matches the committed ink.
        // Never accept an unconfirmed append, or issue a command on the user's behalf.
        if waiting == nil {
            guard observed == nil, matchesCommitted(surface.drawing) else { return }
        }
        lastInputIssue = InputIssue(cause: .confirmationTimeout, edit: waiting?.edit, pendingCount: released)
        guard let request = waiting else {
            replaceInputSurface()
            notify()
            return
        }
        replaceInputSurface()
        if request.edit == .clear {
            settle()
        } else {
            waiting = nil
            notify()
            request.completion(.failure(.interrupted))
        }
    }

    /// Acknowledge an interrupted gesture. Keep confirmed strokes and both history stacks.
    public func resumeInput() {
        guard interrupted, window != nil else { return }
        interrupted = false
        replaceInputSurface()
        notify()
    }

    private func replaceInputSurface() {
        // An end without a corresponding change can be a rejected touch. Retire
        // its input source so a late callback cannot append to a new drawing.
        systemTools.detach()
        surface.delegate = nil
        surface.bridge.allowed = (false, false)
        surface.drawingGestureRecognizer.removeTarget(self, action: #selector(gestureChanged))
        surface.removeFromSuperview()
        surface = WritingSurface()
        confirmationDeadline = nil
        observed = nil
        released = 0
        lastEndMayCancel = false
        installSurface()
    }

    private func settle() {
        if released == 0 {
            timeout?.cancel()
            timeout = nil
            confirmationDeadline = nil
        } else if !contact, timeout == nil, let deadline = confirmationDeadline {
            let work = DispatchWorkItem { [weak self] in self?.confirmationExpired() }
            timeout = work
            DispatchQueue.main.asyncAfter(deadline: deadline, execute: work)
        }
        guard !contact, released == 0, let request = waiting else {
            configureInput()
            notify()
            return
        }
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

    private func fail(_ cause: InputIssue.Cause) {
        lastInputIssue = InputIssue(cause: cause, edit: waiting?.edit, pendingCount: released)
        interrupted = true
        contact = false
        observed = nil
        released = 0
        timeout?.cancel()
        timeout = nil
        confirmationDeadline = nil
        let request = waiting
        waiting = nil
        inputNeedsUpdate = true
        configureInput()
        notify()
        request?.completion(.failure(.interrupted))
    }

    private func notify() {
        let bridge = surface.bridge
        let previous = bridge.allowed
        bridge.allowed = (acceptsCommands && released == 0 && history.canUndo,
                          acceptsCommands && released == 0 && history.canRedo)
        if previous != bridge.allowed {
            NotificationCenter.default.post(name: .NSUndoManagerDidCloseUndoGroup, object: bridge)
        }
        onStateChange?(state)
    }
}
