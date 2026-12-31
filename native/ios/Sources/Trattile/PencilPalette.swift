import UIKit

/// Optional shortcuts for an editor with a pen and two erasers.
/// Retain one instance alongside the editor. Route actions through the host's
/// existing controls so keyboard, Pencil and touch share the same history.
@MainActor public final class PencilPalette: NSObject, UIPencilInteractionDelegate, UIPopoverPresentationControllerDelegate {
    public enum Action: CaseIterable { case pen, eraser, partial, undo, redo }

    /// Preferred local eraser diameter in PencilKit view points, kept for this session only.
    public private(set) var partialWidth: CGFloat = 36
    private var lastEraser: Action = .eraser
    private weak var canvas: InkCanvas?
    private weak var popup: UIViewController?
    private let handler: (Action) -> Void
    private let interaction = UIPencilInteraction()

    public init(canvas: InkCanvas, onAction: @escaping (Action) -> Void) {
        self.canvas = canvas
        handler = onAction
        super.init()
        if canvas.tool.brush != nil { partialWidth = InkTool.eraser(for: canvas.tool, mode: .partial).width }
        synchronize(canvas.tool)
        interaction.delegate = self
        canvas.shortcuts?.detach()
        canvas.shortcuts = self
        canvas.addInteraction(interaction)
        setSystemActive(canvas.showsSystemTools)
    }

    // Follow the applied tool regardless of whether it came from the host,
    // the system picker, a Pencil shortcut or the palette itself.
    func synchronize(_ tool: InkTool) {
        if tool.eraserMode == .stroke { lastEraser = .eraser }
        if tool.eraserMode == .partial {
            lastEraser = .partial
            partialWidth = tool.width
        }
        if #available(iOS 16.4, *) {
            let widths = InkTool.partialWidths
            partialWidth = min(widths.upperBound, max(widths.lowerBound, partialWidth))
        }
    }

    func setSystemActive(_ active: Bool) {
        if active { popup?.dismiss(animated: false) }
        interaction.isEnabled = !active
    }

    /// Unregister before replacing the palette on a retained editor.
    public func detach() {
        popup?.dismiss(animated: false)
        canvas?.removeInteraction(interaction)
        if canvas?.shortcuts === self { canvas?.shortcuts = nil }
        canvas = nil
    }

    public func pencilInteractionDidTap(_ interaction: UIPencilInteraction) {
        handle(UIPencilInteraction.preferredTapAction, at: nil)
    }

    @available(iOS 17.5, *)
    public func pencilInteraction(_ interaction: UIPencilInteraction, didReceiveTap tap: UIPencilInteraction.Tap) {
        handle(UIPencilInteraction.preferredTapAction, at: tap.hoverPose?.location)
    }

    @available(iOS 17.5, *)
    public func pencilInteraction(_ interaction: UIPencilInteraction, didReceiveSqueeze squeeze: UIPencilInteraction.Squeeze) {
        guard squeeze.phase == .ended else { return }
        handle(UIPencilInteraction.preferredSqueezeAction, at: squeeze.hoverPose?.location)
    }

    private var activeCanvas: InkCanvas? {
        guard let canvas, canvas.window != nil, canvas.acceptsCommands else { return nil }
        var responder: UIResponder? = canvas
        while let node = responder {
            if let view = node as? UIView,
               !view.isUserInteractionEnabled || view.isHidden || view.alpha <= 0.01 { return nil }
            if let presented = (node as? UIViewController)?.presentedViewController, presented !== popup { return nil }
            responder = node.next
        }
        return canvas
    }

    func handle(_ preference: UIPencilPreferredAction, at location: CGPoint?) {
        guard let canvas = activeCanvas, !canvas.showsSystemTools else { return }
        if preference == .switchEraser || preference == .switchPrevious {
            popup?.dismiss(animated: false)
            handler(canvas.tool.isEraser ? .pen : lastEraser)
        } else if #available(iOS 17.5, *), preference == .showContextualPalette {
            if let popup { popup.dismiss(animated: true); return }
            let point = location.flatMap { canvas.bounds.contains($0) ? $0 : nil }
                ?? CGPoint(x: canvas.bounds.midX, y: canvas.bounds.midY)
            show(from: canvas, rect: CGRect(origin: point, size: CGSize(width: 1, height: 1)))
        }
    }

    /// Show the same controls from an on-screen button.
    public func show(from source: UIView) { show(from: source, rect: source.bounds) }

    private func show(from source: UIView, rect: CGRect) {
        guard let canvas = activeCanvas, let window = canvas.window, source.window === window else { return }
        var responder: UIResponder? = canvas
        while let node = responder, !(node is UIViewController) { responder = node.next }
        guard let host = responder as? UIViewController, host.presentedViewController == nil else { return }

        let menu = UIViewController()
        menu.modalPresentationStyle = .popover
        guard let popover = menu.popoverPresentationController else { return }
        popover.delegate = self
        popover.sourceView = source
        popover.sourceRect = rect
        if source !== canvas { popover.permittedArrowDirections = [.up, .down] }
        let stack = UIStackView()
        stack.distribution = .fillEqually
        stack.spacing = 4
        stack.translatesAutoresizingMaskIntoConstraints = false
        let state = canvas.state
        let chinese = Bundle.main.preferredLocalizations.first?.hasPrefix("zh") == true
        for action in Action.allCases {
            let label: String
            let icon: String
            let enabled: Bool
            let selected: Bool
            switch action {
            case .pen:
                (label, icon) = (chinese ? "画笔" : "Pen", "pencil.tip")
                (enabled, selected) = (true, canvas.tool.brush != nil)
            case .eraser:
                (label, icon) = (chinese ? "整笔橡皮" : "Stroke eraser", "eraser")
                (enabled, selected) = (true, canvas.tool.eraserMode == .stroke)
            case .partial:
                (label, icon) = (chinese ? "局部橡皮" : "Partial eraser", "eraser.line.dashed")
                (enabled, selected) = (true, canvas.tool.eraserMode == .partial)
            case .undo:
                (label, icon) = (chinese ? "撤销" : "Undo", "arrow.uturn.backward")
                (enabled, selected) = (state.canUndo || state.isSettling, false)
            case .redo:
                (label, icon) = (chinese ? "重做" : "Redo", "arrow.uturn.forward")
                (enabled, selected) = (state.canRedo && !state.isSettling, false)
            }
            var style = selected ? UIButton.Configuration.tinted() : .plain()
            style.cornerStyle = .medium
            style.contentInsets = NSDirectionalEdgeInsets(top: 5, leading: 1, bottom: 5, trailing: 1)
            style.title = chinese ? label : (action == .eraser ? "Stroke" : action == .partial ? "Partial" : label)
            style.titleTextAttributesTransformer = .init { input in
                var result = input
                result.font = UIFont.systemFont(ofSize: 11, weight: .medium)
                return result
            }
            style.imagePlacement = .top
            style.imagePadding = 4
            style.image = UIImage(systemName: icon) ?? UIImage(systemName: action == .partial ? "circle.dashed" : "pencil.slash")
            style.baseForegroundColor = selected ? canvas.tintColor : .label
            let button = UIButton(configuration: style, primaryAction: UIAction { [weak self, weak menu] _ in
                menu?.dismiss(animated: false) {
                    guard let self, self.activeCanvas != nil else { return }
                    self.handler(action)
                }
            })
            button.accessibilityIdentifier = "trattile.palette.\(action)"
            button.accessibilityLabel = label
            button.isEnabled = enabled
            if selected { button.accessibilityTraits.insert(.selected) }
            stack.addArrangedSubview(button)
        }
        let body = UIStackView(arrangedSubviews: [stack])
        body.axis = .vertical
        body.spacing = 4
        body.translatesAutoresizingMaskIntoConstraints = false
        if canvas.tool.eraserMode == .partial, #available(iOS 16.4, *) {
            let slider = UISlider()
            let range = InkTool.partialWidths
            slider.minimumValue = Float(range.lowerBound)
            slider.maximumValue = Float(range.upperBound)
            slider.value = Float(partialWidth)
            slider.accessibilityIdentifier = "trattile.palette.width"
            slider.accessibilityLabel = chinese ? "局部橡皮直径" : "Partial eraser diameter"
            slider.addAction(UIAction { [weak self, weak slider] _ in
                guard let self, let slider, let editor = self.activeCanvas, editor.tool.eraserMode == .partial else { return }
                if let next = try? InkTool(eraserDiameter: CGFloat(slider.value), mode: .partial) { editor.tool = next }
            }, for: .valueChanged)
            let size = UIStackView(arrangedSubviews: [UIImageView(image: UIImage(systemName: "circlebadge")), slider,
                                                       UIImageView(image: UIImage(systemName: "circle"))])
            size.alignment = .center
            size.spacing = 10
            body.addArrangedSubview(size)
        }
        menu.view.addSubview(body)
        let safe = menu.view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            body.leadingAnchor.constraint(equalTo: safe.leadingAnchor, constant: 8),
            body.trailingAnchor.constraint(equalTo: safe.trailingAnchor, constant: -8),
            body.topAnchor.constraint(equalTo: safe.topAnchor, constant: 8),
            body.bottomAnchor.constraint(equalTo: safe.bottomAnchor, constant: -8)
        ])
        menu.preferredContentSize = CGSize(width: min(320, window.bounds.width - 32), height: body.arrangedSubviews.count > 1 ? 116 : 76)
        popup = menu
        host.present(menu, animated: true)
    }

    public func adaptivePresentationStyle(for controller: UIPresentationController,
                                          traitCollection: UITraitCollection) -> UIModalPresentationStyle { .none }
}
