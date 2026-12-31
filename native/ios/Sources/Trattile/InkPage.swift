import PencilKit

public enum InkFailure: String, LocalizedError {
    case invalidConfiguration, activeInput, busy, interrupted
    case noInk, invalidOutput, invalidDraft, wrongPage, limitExceeded

    public var recoverySuggestion: String? {
        guard self == .interrupted else { return nil }
        return Bundle.main.preferredLocalizations.first?.hasPrefix("zh") == true
            ? "刚才的笔迹可能不完整。请检查后再试。"
            : "Some recent strokes may be missing. Check your work before trying again."
    }
}

/// Identity and size in logical units. Change the revision when replacing the background.
public struct InkPage: Equatable, Codable, Sendable {
    public let id: String
    public let contentRevision: String
    public let width: Int
    public let height: Int

    public init(id: String, contentRevision: String, width: Int, height: Int) throws {
        guard [id, contentRevision].allSatisfy({
            !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && $0.utf16.count <= 256
        }), (1...16384).contains(width), (1...16384).contains(height) else {
            throw InkFailure.invalidConfiguration
        }
        self.id = id
        self.contentRevision = contentRevision
        self.width = width
        self.height = height
    }

    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        try self.init(id: values.decode(String.self, forKey: .id),
                      contentRevision: values.decode(String.self, forKey: .contentRevision),
                      width: values.decode(Int.self, forKey: .width),
                      height: values.decode(Int.self, forKey: .height))
    }

    var rect: CGRect { CGRect(x: 0, y: 0, width: width, height: height) }
}

public enum InkBrush: CaseIterable {
    case pen, pencil, marker, monoline, fountainPen, watercolor, crayon, reed

    public static var available: [Self] { allCases.filter { $0.ink != nil } }

    var ink: PKInkingTool.InkType? {
        switch self {
        case .pen: return .pen
        case .pencil: return .pencil
        case .marker: return .marker
        case .monoline: if #available(iOS 17, *) { return .monoline }
        case .fountainPen: if #available(iOS 17, *) { return .fountainPen }
        case .watercolor: if #available(iOS 17, *) { return .watercolor }
        case .crayon: if #available(iOS 17, *) { return .crayon }
        case .reed: if #available(iOS 26, *) { return .reed }
        }
        return nil
    }

    @available(iOS 17, *)
    static var version: PKContentVersion {
        // Xcode 26 ships a PencilKit SDK without the stroke render state version.
        #if compiler(>=6.4)
        if #available(iOS 27, *) { return .version5 }
        #endif
        if #available(iOS 26, *) { return .version4 }
        if #available(iOS 17.5, *) { return .version3 }
        return .version2
    }
}

public enum EraserMode { case stroke, partial }
public enum InkGuide: String, CaseIterable { case line, rectangle, ellipse }

/// Pen widths use page units and colors use sRGB. A fixed-width eraser uses canvas view points.
/// PencilKit constrains widths to the active native tool's range.
public struct InkTool: Equatable {
    public let width: CGFloat
    public let argb: UInt32
    public let brush: InkBrush?
    public let guide: InkGuide?
    public let eraserMode: EraserMode?
    public var isEraser: Bool { eraserMode != nil }
    public var isLasso: Bool { !isEraser && brush == nil }
    static let widths: ClosedRange<CGFloat> = 0.5...256

    public init(penWidth: CGFloat = 6, argb: UInt32 = 0xff182338, kind: InkBrush = .pen,
                guide: InkGuide? = nil) throws {
        guard Self.widths.contains(penWidth), argb >> 24 != 0, kind.ink != nil else {
            throw InkFailure.invalidConfiguration
        }
        width = penWidth
        self.argb = argb
        brush = kind
        self.guide = guide
        eraserMode = nil
    }

    public init(eraserDiameter: CGFloat, mode: EraserMode = .stroke) throws {
        guard Self.widths.contains(eraserDiameter) else { throw InkFailure.invalidConfiguration }
        width = eraserDiameter
        argb = 0x40788099
        brush = nil
        guide = nil
        eraserMode = mode
    }

    private init(lasso: Void) {
        width = 1
        argb = 0
        brush = nil
        guide = nil
        eraserMode = nil
    }

    public static let lasso = InkTool(lasso: ())

    @available(iOS 16.4, *)
    static var partialWidths: ClosedRange<CGFloat> {
        let range = PKEraserTool.EraserType.fixedWidthBitmap.validWidthRange
        return max(widths.lowerBound, range.lowerBound)...min(widths.upperBound, range.upperBound)
    }

    static func eraser(for pen: InkTool, mode: EraserMode) -> InkTool {
        let diameter = min(widths.upperBound, max(widths.lowerBound, pen.width * 5))
        return try! InkTool(eraserDiameter: diameter, mode: mode)
    }

    var native: any PKTool {
        if let type = brush?.ink {
            func channel(_ shift: Int) -> CGFloat { CGFloat((argb >> shift) & 255) / 255 }
            let color = UIColor(red: channel(16), green: channel(8), blue: channel(0), alpha: channel(24))
            return PKInkingTool(type, color: color, width: width)
        }
        guard let eraserMode else { return PKLassoTool() }
        if eraserMode == .stroke { return PKEraserTool(.vector) }
        if #available(iOS 16.4, *) {
            let range = PKEraserTool.EraserType.fixedWidthBitmap.validWidthRange
            return PKEraserTool(.fixedWidthBitmap, width: min(range.upperBound, max(width, range.lowerBound)))
        }
        return PKEraserTool(.bitmap)
    }

    init?(native: any PKTool, guide: InkGuide? = nil) {
        if let pen = native as? PKInkingTool {
            guard let kind = InkBrush.available.first(where: { $0.ink == pen.inkType }) else { return nil }
            let color = pen.color.resolvedColor(with: UITraitCollection(userInterfaceStyle: .light))
            var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
            guard color.getRed(&r, green: &g, blue: &b, alpha: &a) else { return nil }
            let argb = [a, r, g, b].reduce(UInt32(0)) { ($0 << 8) | UInt32((min(1, max(0, $1)) * 255).rounded()) }
            try? self.init(penWidth: min(256, max(0.5, pen.width)), argb: argb, kind: kind, guide: guide)
        } else if let eraser = native as? PKEraserTool {
            var size: CGFloat = 36
            if #available(iOS 16.4, *), eraser.width > 0 { size = eraser.width }
            try? self.init(eraserDiameter: min(256, max(0.5, size)), mode: eraser.eraserType == .vector ? .stroke : .partial)
        } else if native is PKLassoTool {
            self = .lasso
        } else { return nil }
    }
}

public struct InkState: Equatable {
    public let revision: Int
    public let strokeCount: Int
    public let isDrawing: Bool
    public let isSettling: Bool
    public let canUndo: Bool
    public let canRedo: Bool
    public let interrupted: Bool
}

struct InkHistory {
    private(set) var snapshot: InkSnapshot
    private var past: [PKDrawing] = []
    private var future: [PKDrawing] = []
    var canUndo: Bool { !past.isEmpty }
    var canRedo: Bool { !future.isEmpty }
    var offsets: ClosedRange<Int> { (-past.count)...future.count }

    func preview(_ offset: Int) -> PKDrawing {
        guard offsets.contains(offset), offset != 0 else { return snapshot.drawing }
        return offset < 0 ? past[past.count + offset] : future[future.count - offset]
    }

    mutating func seek(_ offset: Int) {
        guard offsets.contains(offset) else { return }
        for _ in 0..<abs(offset) {
            if offset < 0 { undo() } else { redo() }
        }
    }

    init(_ initial: InkSnapshot) { snapshot = initial }

    mutating func replace(_ drawing: PKDrawing) {
        if past.count == 64 { past.removeFirst() }
        past.append(snapshot.drawing)
        future.removeAll()
        move(drawing)
    }

    mutating func undo() {
        guard let drawing = past.popLast() else { return }
        future.append(snapshot.drawing)
        move(drawing)
    }

    mutating func redo() {
        guard let drawing = future.popLast() else { return }
        past.append(snapshot.drawing)
        move(drawing)
    }

    private mutating func move(_ drawing: PKDrawing) {
        snapshot = InkSnapshot(page: snapshot.page, revision: snapshot.revision + 1, drawing: drawing)
    }
}
