import UIKit

/// Optional shortcuts for an editor with a pen and a whole-stroke eraser.
/// Retain one instance alongside the editor. Route actions through the host's
/// existing controls so keyboard, Pencil and touch share the same history.
@MainActor public final class PencilPalette: NSObject, UIPencilInteractionDelegate, UIPopoverPresentationControllerDelegate {
    public enum Action: CaseIterable { case pen, eraser, undo, redo }

    private weak var canvas: InkCanvas?
    private weak var popup: UIViewController?
    private let handler: (Action) -> Void
    private let interaction = UIPencilInteraction()

    public init(canvas: InkCanvas, onAction: @escaping (Action) -> Void) {
        self.canvas = canvas
        handler = onAction
        super.init()
        interaction.delegate = self
        canvas.addInteraction(interaction)
    }

    /// Unregister before replacing the palette on a retained editor.
    public func detach() {
        popup?.dismiss(animated: false)
        canvas?.removeInteraction(interaction)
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
        guard let canvas = activeCanvas else { return }
        if preference == .switchEraser || preference == .switchPrevious {
            popup?.dismiss(animated: false)
            handler(canvas.tool.isEraser ? .pen : .eraser)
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
                (enabled, selected) = (true, !canvas.tool.isEraser)
            case .eraser:
                (label, icon) = (chinese ? "整笔橡皮" : "Stroke eraser", "eraser")
                (enabled, selected) = (true, canvas.tool.isEraser)
            case .undo:
                (label, icon) = (chinese ? "撤销" : "Undo", "arrow.uturn.backward")
                (enabled, selected) = (state.canUndo || state.isSettling, false)
            case .redo:
                (label, icon) = (chinese ? "重做" : "Redo", "arrow.uturn.forward")
                (enabled, selected) = (state.canRedo && !state.isSettling, false)
            }
            var style = selected ? UIButton.Configuration.tinted() : .plain()
            style.cornerStyle = .capsule
            style.image = UIImage(systemName: icon) ?? UIImage(systemName: "pencil.slash")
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
        menu.view.addSubview(stack)
        let safe = menu.view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: safe.leadingAnchor, constant: 8),
            stack.trailingAnchor.constraint(equalTo: safe.trailingAnchor, constant: -8),
            stack.topAnchor.constraint(equalTo: safe.topAnchor, constant: 8),
            stack.bottomAnchor.constraint(equalTo: safe.bottomAnchor, constant: -8)
        ])
        menu.preferredContentSize = CGSize(width: 220, height: 64)
        popup = menu
        host.present(menu, animated: true)
    }

    public func adaptivePresentationStyle(for controller: UIPresentationController,
                                          traitCollection: UITraitCollection) -> UIModalPresentationStyle { .none }
}
