import XCTest
import PencilKit
@testable import Trattile

final class InkTests: XCTestCase {
    private let page = try! InkPage(id: "slide/3", contentRevision: "sample", width: 1920, height: 1080)

    private func line(x: CGFloat = 1440, y: CGFloat = 270) -> PKStroke {
        let points = [0, 10, 20, 30].map {
            PKStrokePoint(location: CGPoint(x: x + CGFloat($0), y: y), timeOffset: Double($0) / 1000,
                          size: CGSize(width: 12, height: 12), opacity: 1, force: 1, azimuth: 0, altitude: .pi / 2)
        }
        return PKStroke(ink: PKInk(.pen, color: .black),
                        path: PKStrokePath(controlPoints: points, creationDate: Date()))
    }

    func testDraftChecksIdentityRevisionSizeAndCorruption() throws {
        let original = InkSnapshot(page: page, revision: 12, drawing: PKDrawing(strokes: [line()]))
        let data = try original.draft()
        let value = try InkSnapshot.restore(page: page, data: data)
        XCTAssertEqual(value.inkBounds, original.inkBounds)
        XCTAssertEqual(value.strokeCount, 1)
        XCTAssertEqual(value.revision, 0)
        for other in [
            try InkPage(id: "slide/4", contentRevision: "sample", width: 1920, height: 1080),
            try InkPage(id: page.id, contentRevision: "changed", width: 1920, height: 1080),
            try InkPage(id: page.id, contentRevision: "sample", width: 1080, height: 1920)
        ] {
            XCTAssertThrowsError(try InkSnapshot.restore(page: other, data: data)) {
                XCTAssertEqual($0 as? InkFailure, .wrongPage)
            }
        }
        XCTAssertThrowsError(try InkSnapshot.restore(page: page, data: data.dropLast()))
        var changed = data
        changed[10] ^= 1
        XCTAssertThrowsError(try InkSnapshot.restore(page: page, data: changed))
    }

    func testHistoryBranchesAndImmutableSnapshot() throws {
        var history = InkHistory(InkSnapshot(page: page))
        history.replace(PKDrawing(strokes: [line()]))
        history.replace(PKDrawing(strokes: [line(), line(y: 450)]))
        let saved = history.snapshot
        history.undo()
        XCTAssertEqual(history.snapshot.strokeCount, 1)
        history.redo()
        XCTAssertEqual(history.snapshot.strokeCount, 2)
        history.undo()
        history.replace(PKDrawing())
        XCTAssertFalse(history.canRedo)
        XCTAssertEqual(history.snapshot.revision, 6)
        XCTAssertEqual(saved.strokeCount, 2)
    }

    func testTransparentCropAndRegistration() throws {
        let snapshot = InkSnapshot(page: page, revision: 1, drawing: PKDrawing(strokes: [line()]))
        let png = try snapshot.png(width: 480, height: 180, crop: .ink, padding: 12)
        let image = try XCTUnwrap(UIImage(data: png)?.cgImage)
        XCTAssertEqual(image.width, 480)
        XCTAssertEqual(image.height, 180)
        let ink = try bounds(image)
        XCTAssertGreaterThan(ink.width, 60)
        XCTAssertGreaterThanOrEqual(ink.minY, 11)
        XCTAssertLessThanOrEqual(ink.maxY, 169)
        XCTAssertEqual(ink.midX, 240, accuracy: 4)
        let full = try bounds(XCTUnwrap(snapshot.render(width: 1920, height: 1080).cgImage))
        XCTAssertEqual(full.midX, 1455, accuracy: 4)
        XCTAssertEqual(full.midY, 270, accuracy: 4)
    }

    private func bounds(_ image: CGImage) throws -> CGRect {
        var bytes = [UInt8](repeating: 0, count: image.width * image.height * 4)
        return try bytes.withUnsafeMutableBytes { pixels in
            let context = try XCTUnwrap(CGContext(data: pixels.baseAddress, width: image.width, height: image.height,
                                                  bitsPerComponent: 8, bytesPerRow: image.width * 4, space: CGColorSpaceCreateDeviceRGB(),
                                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
            context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
            var rect = CGRect.null
            for index in 0..<(image.width * image.height) where pixels[index * 4 + 3] > 8 {
                rect = rect.union(CGRect(x: index % image.width, y: index / image.width, width: 1, height: 1))
            }
            return rect
        }
    }

    func testValidationAndEmptyPage() throws {
        let empty = InkSnapshot(page: page)
        XCTAssertNil(empty.inkBounds)
        XCTAssertThrowsError(try empty.png(width: 200, height: 50, crop: .ink))
        XCTAssertThrowsError(try empty.png(width: Int.max, height: Int.max))
        XCTAssertThrowsError(try empty.png(width: 10, height: 10, padding: 5))
        XCTAssertThrowsError(try InkTool(penWidth: .nan))
        XCTAssertThrowsError(try InkTool(penWidth: 4, argb: 0))
        XCTAssertThrowsError(try InkPage(id: "", contentRevision: "v", width: 10, height: 10))
        let data = try empty.draft()
        XCTAssertEqual(try InkSnapshot.restore(page: page, data: data).strokeCount, 0)
    }

    @MainActor func testPenDeliveryOrderingAndRequestCutoff() {
        let editor = InkCanvas(page: page)
        editor.penBegan()
        editor.finish { result in
            guard case .failure(.activeInput) = result else { return XCTFail("Active contact was delivered") }
        }
        editor.penEnded(cancelled: false)
        editor.penBegan()
        editor.penEnded(cancelled: false)
        XCTAssertTrue(editor.state.isSettling)
        var results: [Int] = []
        editor.finish { results.append((try? $0.get().strokeCount) ?? -1) }
        editor.undo { result in
            guard case .failure(.busy) = result else { return XCTFail("Unexpected command overlap") }
        }
        XCTAssertTrue(results.isEmpty)
        let first = line()
        editor.drawingChanged(PKDrawing(strokes: [first]))
        XCTAssertTrue(results.isEmpty)
        let both = PKDrawing(strokes: [first, line(y: 500)])
        editor.drawingChanged(both)
        editor.drawingChanged(both)
        XCTAssertEqual(results, [2])
        XCTAssertFalse(editor.state.isSettling)
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 1) }
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 0) }
    }

    @MainActor func testDrawingBeforeEndCancellationAndLateCallback() {
        let editor = InkCanvas(page: page)
        let drawing = PKDrawing(strokes: [line()])
        editor.penBegan()
        editor.drawingChanged(drawing)
        XCTAssertTrue(editor.state.isDrawing)
        XCTAssertEqual(editor.committed.strokeCount, 0)
        editor.cancelInput()
        editor.drawingChanged(drawing)
        XCTAssertFalse(editor.state.isDrawing)
        XCTAssertEqual(editor.committed.strokeCount, 0)
        editor.penBegan()
        editor.drawingChanged(drawing)
        editor.penEnded(cancelled: false)
        XCTAssertEqual(editor.committed.strokeCount, 1)
        XCTAssertEqual(editor.committed.revision, 1)
    }

    @MainActor func testCoalescedAppendsAndDetachDoNotCrossSessions() {
        let editor = InkCanvas(page: page)
        for _ in 0..<2 {
            editor.penBegan()
            editor.penEnded(cancelled: false)
        }
        editor.drawingChanged(PKDrawing(strokes: [line(), line(y: 140)]))
        XCTAssertEqual(editor.committed.revision, 2)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 400, height: 240))
        window.addSubview(editor)
        editor.penBegan()
        editor.penEnded(cancelled: false)
        var interruptions = 0
        editor.finish { response in
            if case .failure(.interrupted) = response { interruptions += 1 }
        }
        editor.removeFromSuperview()
        editor.drawingChanged(PKDrawing(strokes: [line(), line(), line()]))
        XCTAssertEqual(interruptions, 1)
        XCTAssertEqual(editor.committed.strokeCount, 2)
        XCTAssertTrue(editor.state.interrupted)
    }

    @MainActor func testEraserAndCanvasHistory() throws {
        let path = CGMutablePath()
        path.move(to: CGPoint(x: 1455, y: 210))
        path.addLine(to: CGPoint(x: 1455, y: 430))
        XCTAssertTrue(StrokeEraser.hits(line(), sweep: path, diameter: 30))
        XCTAssertFalse(StrokeEraser.hits(line(y: 560), sweep: path, diameter: 30))
        let editor = InkCanvas(initial: InkSnapshot(page: page, revision: 0, drawing: PKDrawing(strokes: [line()])))
        editor.frame = CGRect(x: 0, y: 0, width: 384, height: 400)
        editor.layoutIfNeeded()
        XCTAssertTrue(editor.point(inside: CGPoint(x: 280, y: 188), with: nil))
        XCTAssertFalse(editor.point(inside: CGPoint(x: 80, y: 12), with: nil))
        editor.clear { XCTAssertEqual(try? $0.get().strokeCount, 0) }
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 1) }
        editor.finish { XCTAssertEqual(try? $0.get().revision, 2) }
        editor.redo { XCTAssertEqual(try? $0.get().strokeCount, 0) }
    }
}
