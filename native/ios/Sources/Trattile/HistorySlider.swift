import UIKit

/// A local, transient preview. No stroke data leaves the editor or enters the slider.
@MainActor final class HistorySlider: UILongPressGestureRecognizer {
    weak var editor: InkCanvas?
    private let panel = UIVisualEffectView(effect: UIBlurEffect(style: .systemThickMaterial))
    private let progress = UISlider()
    private let label = UILabel()
    private var anchor: CGFloat = 0
    private var step: CGFloat = 22
    private var offset = 0
    private var range = 0...0
    private let feedback = UISelectionFeedbackGenerator()

    init(editor: InkCanvas) {
        self.editor = editor
        super.init(target: nil, action: nil)
        addTarget(self, action: #selector(track))
        minimumPressDuration = 0.42
        panel.isUserInteractionEnabled = false
        panel.layer.cornerRadius = 18
        panel.clipsToBounds = true
        panel.accessibilityIdentifier = "trattile.history"
        label.font = .monospacedDigitSystemFont(ofSize: 14, weight: .medium)
        label.textAlignment = .center
        panel.contentView.addSubview(label)
        panel.contentView.addSubview(progress)
    }

    @objc private func track() {
        guard let editor, let window = view?.window else { cancelPreview(); return }
        switch state {
        case .began:
            guard let available = editor.beginPreview(self) else { return }
            range = available
            anchor = location(in: window).x
            let dx = min((anchor - 12) / CGFloat(max(1, -range.lowerBound)),
                         (window.bounds.width - anchor - 12) / CGFloat(max(1, range.upperBound)))
            step = max(2, min(25, dx))
            offset = 0
            let width = min(window.bounds.width - 32, 320)
            let top = max(window.safeAreaInsets.top, location(in: window).y - 92)
            panel.frame = CGRect(x: min(max(16, anchor - width / 2), window.bounds.width - width - 16),
                                 y: top, width: width, height: 58)
            progress.frame = CGRect(x: 18, y: 8, width: width - 112, height: 42)
            label.frame = CGRect(x: width - 87, y: 0, width: 80, height: 58)
            progress.minimumValue = Float(range.lowerBound)
            progress.maximumValue = Float(range.upperBound)
            window.addSubview(panel)
            update()
        case .changed:
            guard panel.superview != nil else { return }
            let delta = Int(((location(in: window).x - anchor) / step).rounded())
            let next = min(range.upperBound, max(range.lowerBound, delta))
            guard next != offset else { return }
            offset = next
            editor.preview(self, offset: next)
            update()
        case .ended:
            panel.removeFromSuperview()
            editor.endPreview(self, offset: offset)
        case .cancelled, .failed:
            cancelPreview()
        default: break
        }
    }

    private func update() {
        progress.value = Float(offset)
        label.text = "\(offset - range.lowerBound) / \(range.upperBound - range.lowerBound)"
        feedback.selectionChanged()
    }

    func cancelPreview() {
        panel.removeFromSuperview()
        editor?.endPreview(self, offset: 0)
    }
}
