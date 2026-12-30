import UIKit

/// Optional signing UI. Place inside the host's safe area and remove it after acceptance or cancellation.
@MainActor public final class SignaturePad: UIView {
    public let canvas: InkCanvas
    /// Success contains an immutable working copy. The host owns image encoding, storage and dismissal.
    public var onFinish: InkCanvas.Completion?
    public var onCancel: (() -> Void)?

    /// A host may explicitly expose the unrestricted system picker alongside the compact controls.
    public var allowsExtendedTools = false {
        didSet {
            drawingTools.isHidden = !allowsExtendedTools
            if !allowsExtendedTools { canvas.showsSystemTools = false }
            setNeedsLayout()
        }
    }
    private let drawingTools = UIButton(type: .system)
    private let paper = UIView()
    private let guide = CAShapeLayer()
    private let header = UIStackView()
    private let actions = UIStackView()
    private let hint = UILabel()
    private let resume = UIButton(type: .system)
    private let done = UIButton(type: .system)
    private let undo = UIButton(type: .system)
    private let redo = UIButton(type: .system)
    private let clear = UIButton(type: .system)
    private let tools = UIButton(type: .system)
    private var shortcuts: PencilPalette?
    private var pen: InkTool
    private var working = false
    private var cancelled = false

    public convenience init(page: InkPage) { self.init(initial: InkSnapshot(page: page)) }

    public init(initial: InkSnapshot) {
        canvas = InkCanvas(initial: initial)
        pen = try! InkTool(penWidth: min(256, max(0.5, CGFloat(initial.page.width) / 142)))
        super.init(frame: .zero)
        backgroundColor = .systemGroupedBackground
        let chinese = Bundle.main.preferredLocalizations.first?.hasPrefix("zh") == true
        func text(_ en: String, _ zh: String) -> String { chinese ? zh : en }
        let cancel = UIButton(type: .system)
        func configure(_ button: UIButton, _ title: String?, _ id: String, _ action: Selector) {
            if let title { button.setTitle(title, for: .normal) }
            button.accessibilityIdentifier = "trattile." + id
            button.titleLabel?.font = .preferredFont(forTextStyle: .body)
            button.titleLabel?.adjustsFontForContentSizeCategory = true
            button.titleLabel?.adjustsFontSizeToFitWidth = true
            button.titleLabel?.minimumScaleFactor = 0.72
            button.addTarget(self, action: action, for: .touchUpInside)
            button.heightAnchor.constraint(greaterThanOrEqualToConstant: 44).isActive = true
        }
        configure(cancel, text("Cancel", "取消"), "cancel", #selector(discard))
        configure(done, text("Done", "完成"), "done", #selector(submit))
        configure(undo, text("Undo", "撤销"), "undo", #selector(undoEdit))
        configure(redo, text("Redo", "重做"), "redo", #selector(redoEdit))
        canvas.enableHistorySlider(on: undo)
        canvas.enableHistorySlider(on: redo)
        configure(clear, text("Clear", "清空"), "clear", #selector(clearInk))
        configure(resume, text("Last edit interrupted. Tap to resume", "上次操作中断，点此继续书写"),
                  "resume", #selector(resumeInput))
        addSubview(resume)
        configure(tools, nil, "tools", #selector(showTools))
        configure(drawingTools, nil, "drawingTools", #selector(togglePicker))
        drawingTools.setImage(UIImage(systemName: "pencil.tip.crop.circle"), for: .normal)
        drawingTools.setImage(UIImage(systemName: "pencil.tip.crop.circle.fill"), for: .selected)
        drawingTools.accessibilityLabel = text("Drawing tools", "绘图工具")
        drawingTools.isHidden = true
        tools.accessibilityLabel = text("Pen and erasers", "画笔和橡皮")
        var style = UIButton.Configuration.plain()
        style.image = UIImage(systemName: "chevron.down", withConfiguration: UIImage.SymbolConfiguration(pointSize: 11, weight: .semibold))
        style.imagePlacement = .trailing
        style.imagePadding = 4
        style.contentInsets = .zero
        if UIDevice.current.userInterfaceIdiom == .phone {
            style.titleTextAttributesTransformer = .init { input in
                var value = input
                value.font = UIFont.preferredFont(forTextStyle: .subheadline)
                return value
            }
        }
        tools.configuration = style
        clear.tintColor = .systemRed
        done.titleLabel?.font = .preferredFont(forTextStyle: .headline)
        let title = UILabel()
        title.text = text("Signature", "签名")
        title.font = .preferredFont(forTextStyle: .headline)
        title.textAlignment = .center
        title.adjustsFontSizeToFitWidth = true
        title.accessibilityTraits = .header
        cancel.contentHorizontalAlignment = .leading
        done.contentHorizontalAlignment = .trailing
        for stack in [header, actions] {
            stack.distribution = .fillEqually
            stack.axis = .horizontal
            addSubview(stack)
        }
        [cancel, title, done].forEach(header.addArrangedSubview)
        [tools, drawingTools, undo, redo, clear].forEach(actions.addArrangedSubview)
        if UIDevice.current.userInterfaceIdiom == .phone {
            actions.distribution = .fill
            for button in [drawingTools, redo, clear] {
                let width = button.widthAnchor.constraint(equalTo: undo.widthAnchor)
                width.priority = .defaultHigh
                width.isActive = true
            }
            tools.widthAnchor.constraint(equalTo: undo.widthAnchor, multiplier: 1.95).isActive = true
        }
        hint.font = .preferredFont(forTextStyle: .subheadline)
        hint.textColor = .secondaryLabel
        hint.textAlignment = .center
        hint.text = text("Sign above the line with your finger or pen", "请用手指或手写笔在横线上方签名")
        hint.adjustsFontSizeToFitWidth = true
        addSubview(hint)
        addSubview(paper)
        paper.backgroundColor = .white
        paper.layer.cornerRadius = 14
        paper.layer.cornerCurve = .continuous
        paper.layer.borderWidth = 1
        guide.strokeColor = UIColor(white: 0.77, alpha: 1).cgColor
        guide.lineDashPattern = [5, 5]
        paper.layer.addSublayer(guide)
        paper.addSubview(canvas)
        canvas.accessibilityIdentifier = "trattile.canvas"
        canvas.accessibilityLabel = text("Signature area", "签名区域")
        canvas.tool = pen
        shortcuts = PencilPalette(canvas: canvas) { [weak self] in self?.select($0) }
        canvas.onToolsFrameChange = { [weak self] in self?.setNeedsLayout() }
        canvas.onToolChange = { [weak self] tool in
            if tool.brush != nil, tool.guide == nil { self?.pen = tool }
            self?.refresh()
        }
        canvas.onStateChange = { [weak self] _ in self?.refresh() }
        refresh()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    public override func layoutSubviews() {
        super.layoutSubviews()
        let hidden = canvas.toolsFrame(in: self).intersection(bounds)
        let available = hidden.isNull ? bounds.height : max(120, hidden.minY)
        let compact = available < 420
        let inset: CGFloat = compact ? 12 : 20
        let w = max(1, bounds.width - inset * 2)
        let h = max(1, available - (compact ? 100 : 182))
        let page = canvas.committed.page.rect
        let scale = min(w / page.width, h / page.height)
        let size = CGSize(width: page.width * scale, height: page.height * scale)
        let top = compact ? CGFloat(50) : max(74, (available - size.height - 56) * 0.42)
        header.frame = CGRect(x: inset, y: 0, width: w, height: 48)
        paper.frame = CGRect(x: (bounds.width - size.width) / 2, y: top, width: size.width, height: size.height)
        paper.layer.borderColor = UIColor.separator.cgColor
        let line = CGMutablePath()
        line.move(to: CGPoint(x: size.width * 0.08, y: size.height * 0.78))
        line.addLine(to: CGPoint(x: size.width * 0.92, y: size.height * 0.78))
        guide.path = line
        canvas.frame = paper.bounds
        let barWidth = min(w, max(size.width, 300))
        actions.frame = CGRect(x: (bounds.width - barWidth) / 2, y: paper.frame.maxY + (compact ? 0 : 8),
                               width: barWidth, height: 48)
        resume.frame = actions.frame
        hint.isHidden = compact
        hint.frame = CGRect(x: inset, y: actions.frame.maxY + 12, width: w, height: 24)
    }

    private func refresh() {
        let state = canvas.state
        let enabled = !working && !cancelled && !state.interrupted && !state.isDrawing
        actions.isHidden = state.interrupted
        resume.isHidden = !state.interrupted
        resume.isEnabled = !working && !cancelled
        done.isEnabled = enabled && (state.strokeCount > 0 || state.isSettling)
        undo.isEnabled = enabled && (state.canUndo || state.isSettling)
        redo.isEnabled = enabled && state.canRedo && !state.isSettling
        clear.isEnabled = done.isEnabled
        tools.isEnabled = enabled
        drawingTools.isEnabled = enabled
        drawingTools.isSelected = canvas.showsSystemTools
        let erasing = canvas.tool.isEraser
        let chinese = Bundle.main.preferredLocalizations.first?.hasPrefix("zh") == true
        let toolName = canvas.tool.isLasso ? (chinese ? "套索" : "Lasso") :
            canvas.tool.guide != nil ? (chinese ? "图形" : "Shape") :
            canvas.tool.eraserMode == .partial ? (chinese ? "局部擦" : "Partial") :
            erasing ? (chinese ? "橡皮" : "Eraser") : (chinese ? "画笔" : "Pen")
        let phonePen = UIDevice.current.userInterfaceIdiom == .phone && canvas.tool.brush != nil && canvas.tool.guide == nil
        let title = phonePen ? (chinese ? "画笔与橡皮" : "Pen / Eraser") : toolName
        if tools.configuration?.title != title { tools.configuration?.title = title }
        tools.accessibilityValue = toolName
    }

    @objc private func showTools() {
        if canvas.showsSystemTools { canvas.showsSystemTools = false; refresh() }
        shortcuts?.show(from: tools)
    }

    @objc private func togglePicker() {
        canvas.showsSystemTools.toggle()
        refresh()
        setNeedsLayout()
    }

    private func select(_ action: PencilPalette.Action) {
        guard !working, !cancelled else { return }
        switch action {
        case .pen, .eraser, .partial:
            if canvas.tool.brush != nil, canvas.tool.guide == nil { pen = canvas.tool }
            let next: InkTool
            if action == .pen { next = pen }
            else if action == .partial {
                next = (try? InkTool(eraserDiameter: shortcuts?.partialWidth ?? 36, mode: .partial))
                    ?? InkTool.eraser(for: pen, mode: .partial)
            } else { next = InkTool.eraser(for: pen, mode: .stroke) }
            guard next != canvas.tool else { return }
            performEdit(deliver: false, nextTool: next, canvas.finish)
        case .undo: undoEdit()
        case .redo: redoEdit()
        }
    }

    @objc private func discard() {
        guard !cancelled else { return }
        cancelled = true
        canvas.cancelInput()
        refresh()
        onCancel?()
    }

    @objc private func resumeInput() { canvas.resumeInput() }
    @objc private func submit() { performEdit(deliver: true, canvas.finish) }
    @objc private func undoEdit() { performEdit(deliver: false, canvas.undo) }
    @objc private func redoEdit() { performEdit(deliver: false, canvas.redo) }
    @objc private func clearInk() { performEdit(deliver: false, canvas.clear) }

    private func performEdit(deliver: Bool, nextTool: InkTool? = nil,
                             _ edit: (@escaping InkCanvas.Completion) -> Void) {
        guard !working, !cancelled else { return }
        working = true
        refresh()
        edit { [weak self] result in
            guard let self, !self.cancelled else { return }
            if case .success = result, let nextTool { self.canvas.tool = nextTool }
            self.working = false
            self.refresh()
            if case .failure = result { self.onFinish?(result) }
            else if deliver { self.onFinish?(result) }
        }
    }
}
