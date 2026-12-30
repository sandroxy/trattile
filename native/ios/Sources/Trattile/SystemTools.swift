import PencilKit

/// One picker per editor. PencilKit handles native previews, roll, squeeze, taps and ruler gestures.
@MainActor final class SystemTools: NSObject, PKToolPickerObserver {
    weak var editor: InkCanvas?
    private(set) var picker: PKToolPicker?
    private weak var target: PKCanvasView?
    private var synchronizing = false
    private var nativePens = [InkBrush: PKInkingTool]()
    private var eraser: PKEraserTool?
    private var current: InkTool?
    private var ruler = false

    init(editor: InkCanvas) { self.editor = editor }

    func detach() {
        guard let picker, let surface = target else { return }
        synchronizing = true
        picker.removeObserver(self)
        picker.removeObserver(surface)
        picker.setVisible(false, forFirstResponder: surface)
        surface.isRulerActive = false
        if surface.isFirstResponder { surface.resignFirstResponder() }
        if #available(iOS 18, *) { surface.isDrawingEnabled = true }
        target = nil
        synchronizing = false
        editor?.onToolsFrameChange?()
    }

    func synchronize(_ surface: PKCanvasView) {
        guard !synchronizing, let editor else { return }
        guard editor.showsSystemTools, surface.window != nil, editor.isUserInteractionEnabled,
              !editor.state.interrupted else { detach(); return }
        let tool = editor.tool
        if target === surface, tool == current { return }
        let change = tool != current
        if change {
            if let kind = tool.brush, tool.guide == nil, let native = tool.native as? PKInkingTool {
                nativePens[kind] = native
            } else if let native = tool.native as? PKEraserTool { eraser = native }
            detach()
            picker = makePicker(selected: tool)
        }
        guard let picker else { return }
        synchronizing = true
        current = tool
        target = surface
        picker.addObserver(surface)
        picker.addObserver(self)
        picker.setVisible(true, forFirstResponder: surface)
        surface.becomeFirstResponder()
        surface.isRulerActive = ruler && tool.guide == nil
        synchronizing = false
        editor.onToolsFrameChange?()
    }

    func obscuredFrame(in view: UIView) -> CGRect {
        guard target != nil, let picker, picker.isVisible else { return .null }
        return picker.frameObscured(in: view)
    }

    private func makePicker(selected tool: InkTool) -> PKToolPicker {
        let picker: PKToolPicker
        if #available(iOS 18, *) {
            var items = [PKToolPickerItem]()
            let scale = CGFloat(editor?.committed.page.width ?? 1080) / 1080
            for kind in InkBrush.available {
                guard let type = kind.ink else { continue }
                let pen = nativePens[kind]
                let marker = kind == .marker
                let color = pen?.color ?? (marker ? UIColor.systemYellow.withAlphaComponent(0.7) : .black)
                let range = type.validWidthRange
                let width = pen?.width ?? max(type.defaultWidth, scale * (marker ? 28 : 5))
                let item = PKToolPickerInkingItem(type: type, color: color,
                    width: min(range.upperBound, max(range.lowerBound, width)))
                items.append(item)
            }
            let mode = eraser?.eraserType ?? .fixedWidthBitmap
            if mode == .fixedWidthBitmap {
                let range = mode.validWidthRange
                let width = min(range.upperBound, max(range.lowerBound, eraser?.width ?? 40 * scale))
                items.append(PKToolPickerEraserItem(type: mode, width: width))
            } else {
                items.append(PKToolPickerEraserItem(type: mode))
            }
            items += [PKToolPickerLassoItem(), PKToolPickerRulerItem()]
            items += InkGuide.allCases.map { makeItem($0, selected: tool, scale: scale) }
            picker = PKToolPicker(toolItems: items)
        } else {
            picker = PKToolPicker()
        }
        picker.stateAutosaveName = nil
        picker.showsDrawingPolicyControls = false
        picker.colorUserInterfaceStyle = .light
        if #available(iOS 17, *) { picker.maximumSupportedContentVersion = InkBrush.version }
        if #available(iOS 18, *) {
            if let item = picker.toolItems.first(where: { item in
                if let guide = tool.guide { return item.identifier == identifier(guide) }
                if let pen = item as? PKToolPickerInkingItem { return pen.inkingTool.inkType == tool.brush?.ink }
                if tool.isEraser { return item is PKToolPickerEraserItem }
                return tool.isLasso && item is PKToolPickerLassoItem
            }) { picker.selectedToolItem = item }
        } else { picker.selectedTool = tool.native }
        picker.isRulerActive = ruler && tool.guide == nil
        return picker
    }

    private func identifier(_ guide: InkGuide) -> String { "trattile.guide." + guide.rawValue }

    @available(iOS 18, *)
    private func makeItem(_ guide: InkGuide, selected tool: InkTool, scale: CGFloat) -> PKToolPickerCustomItem {
        let chinese = Bundle.main.preferredLocalizations.first?.hasPrefix("zh") == true
        let name: String
        let symbol: String
        switch guide {
        case .line: (name, symbol) = (chinese ? "直线" : "Line", "line.diagonal")
        case .rectangle: (name, symbol) = (chinese ? "矩形" : "Rectangle", "rectangle")
        case .ellipse: (name, symbol) = (chinese ? "椭圆" : "Ellipse", "oval")
        }
        var config = PKToolPickerCustomItem.Configuration(identifier: identifier(guide), name: name)
        let pen = tool.native as? PKInkingTool
        config.defaultColor = pen?.color ?? .systemBlue
        config.allowsColorSelection = true
        config.defaultWidth = tool.guide == guide ? tool.width : min(64, max(2, 6 * scale))
        let weights: [UIImage.SymbolWeight] = [.light, .regular, .bold, .heavy]
        for (i, weight) in weights.enumerated() {
            let width = min(256, max(1, [2, 6, 12, 24][i] * scale))
            config.widthVariants[width] = UIImage(systemName: "line.diagonal",
                withConfiguration: UIImage.SymbolConfiguration(pointSize: 21, weight: weight))
        }
        config.imageProvider = { item in
            let image = UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: 27, weight: .medium))
            let icon = (image ?? UIImage()).withTintColor(item.color, renderingMode: .alwaysOriginal)
            icon.accessibilityLabel = name
            return icon
        }
        return PKToolPickerCustomItem(configuration: config)
    }

    private func receive(_ native: any PKTool, guide: InkGuide? = nil) {
        guard !synchronizing, target != nil, let editor,
              let selected = InkTool(native: native, guide: guide) else { return }
        if let pen = native as? PKInkingTool, let kind = selected.brush, guide == nil { nativePens[kind] = pen }
        if let value = native as? PKEraserTool { eraser = value }
        current = selected
        synchronizing = true
        editor.chooseNativeTool(selected, native: native)
        synchronizing = false
    }

    @available(iOS 18, *)
    func toolPickerSelectedToolItemDidChange(_ toolPicker: PKToolPicker) {
        guard toolPicker === picker, !synchronizing else { return }
        if let item = toolPicker.selectedToolItem as? PKToolPickerCustomItem,
           let guide = InkGuide.allCases.first(where: { identifier($0) == item.identifier }) {
            if toolPicker.isRulerActive { toolPicker.isRulerActive = false }
            receive(PKInkingTool(.monoline, color: item.color, width: item.width), guide: guide)
        } else if let item = toolPicker.selectedToolItem as? PKToolPickerInkingItem {
            receive(item.inkingTool)
        } else if let item = toolPicker.selectedToolItem as? PKToolPickerEraserItem {
            receive(item.eraserTool)
        } else if toolPicker.selectedToolItem is PKToolPickerLassoItem {
            receive(PKLassoTool())
        }
    }

    func toolPickerSelectedToolDidChange(_ toolPicker: PKToolPicker) {
        if #available(iOS 18, *) { return }
        guard toolPicker === picker else { return }
        receive(toolPicker.selectedTool)
    }

    func toolPickerIsRulerActiveDidChange(_ toolPicker: PKToolPicker) {
        if toolPicker === picker, !synchronizing { ruler = toolPicker.isRulerActive }
    }

    func toolPickerFramesObscuredDidChange(_ toolPicker: PKToolPicker) {
        if toolPicker === picker, target != nil { editor?.onToolsFrameChange?() }
    }

    func toolPickerVisibilityDidChange(_ toolPicker: PKToolPicker) {
        toolPickerFramesObscuredDidChange(toolPicker)
    }
}
