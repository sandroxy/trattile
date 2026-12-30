import PencilKit

public enum InkFailure: String, LocalizedError {
    case invalidConfiguration, activeInput, busy, interrupted
    case noInk, invalidOutput, invalidDraft, wrongPage, limitExceeded

    public var recoverySuggestion: String? {
        guard self == .interrupted else { return nil }
        return Bundle.main.preferredLocalizations.first?.hasPrefix("zh") == true
            ? "末笔未能确认。请检查已保留的笔迹，必要时补写后再试。"
            : "The last stroke could not be confirmed. Check the remaining ink and redraw if needed before retrying."
    }
}

/// Identity and size in logical units. Change the revision when replacing the background.
public struct InkPage: Equatable, Codable {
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

/// Widths in page units, colors in sRGB. The eraser removes entire strokes.
public struct InkTool: Equatable {
    public let width: CGFloat
    public let argb: UInt32
    public let isEraser: Bool

    public init(penWidth: CGFloat = 6, argb: UInt32 = 0xff182338) throws {
        guard (0.5...256).contains(penWidth), argb >> 24 != 0 else { throw InkFailure.invalidConfiguration }
        self.width = penWidth
        self.argb = argb
        self.isEraser = false
    }

    public init(eraserDiameter: CGFloat) throws {
        guard (0.5...256).contains(eraserDiameter) else { throw InkFailure.invalidConfiguration }
        width = eraserDiameter
        argb = 0x40788099
        isEraser = true
    }

    var pen: PKInkingTool {
        func channel(_ shift: Int) -> CGFloat { CGFloat((argb >> shift) & 255) / 255 }
        let color = UIColor(red: channel(16), green: channel(8), blue: channel(0), alpha: channel(24))
        return PKInkingTool(.pen, color: color, width: width)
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
