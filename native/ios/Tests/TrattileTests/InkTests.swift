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

    @MainActor func testPointerHoverIsOptInAndDoesNotCancelContact() throws {
        let pointer = InkPointer(page: page)
        pointer.frame = CGRect(x: 0, y: 0, width: 320, height: 320)
        pointer.layoutIfNeeded()
        let hover = try XCTUnwrap(pointer.gestureRecognizers?.compactMap { $0 as? UIHoverGestureRecognizer }.first)
        XCTAssertEqual(hover.allowedTouchTypes, [NSNumber(value: UITouch.TouchType.pencil.rawValue)])
        XCTAssertFalse(pointer.stylusOnly)
        XCTAssertFalse(pointer.allowsStylusHover)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let renderer = UIGraphicsImageRenderer(bounds: pointer.bounds, format: format)
        let left = CGPoint(x: 60, y: 160), right = CGPoint(x: 260, y: 160)
        func visible(_ point: CGPoint) throws -> Bool {
            let image = try XCTUnwrap(renderer.image { _ in pointer.draw(pointer.bounds) }.cgImage)
            let region = CGRect(x: point.x - 5, y: point.y - 5, width: 10, height: 10)
            return try !bounds(XCTUnwrap(image.cropping(to: region))).isNull
        }
        func checkEmpty() throws {
            XCTAssertFalse(try visible(left))
            XCTAssertFalse(try visible(right))
        }
        for mode in [InkPointer.Mode.laser, .spotlight] {
            pointer.mode = mode
            let laser = mode == .laser
            XCTAssertFalse(hover.isEnabled)
            pointer.updateHover(left)
            try checkEmpty()
            pointer.stylusOnly = true
            pointer.begin(left)
            XCTAssertEqual(try visible(left), laser)
            XCTAssertEqual(try visible(right), !laser)
            pointer.end()
            pointer.updateHover(left)
            try checkEmpty()
            pointer.allowsStylusHover = true
            XCTAssertTrue(hover.isEnabled)
            try checkEmpty()
            pointer.updateHover(left)
            XCTAssertEqual(try visible(left), laser)
            XCTAssertEqual(try visible(right), !laser)
            pointer.updateHover(right)
            XCTAssertEqual(try visible(right), laser)
            pointer.updateHover(nil)
            try checkEmpty()
            pointer.updateHover(left)
            pointer.allowsStylusHover = false
            try checkEmpty()
            pointer.stylusOnly = false
            pointer.allowsStylusHover = true
            pointer.updateHover(right)
            pointer.begin(left)
            pointer.updateHover(right)
            pointer.allowsStylusHover = false
            XCTAssertEqual(try visible(left), laser)
            XCTAssertEqual(try visible(right), !laser)
            pointer.end()
            try checkEmpty()
        }
        pointer.allowsStylusHover = true
        pointer.updateHover(left)
        pointer.mode = .fading
        pointer.updateHover(right)
        try checkEmpty()
        pointer.begin(left)
        pointer.end()
        pointer.allowsStylusHover = false
        XCTAssertTrue(try visible(left))
        pointer.clear()
        try checkEmpty()
    }

    @MainActor func testTransientLaserAndFadingInk() async throws {
        let pointer = InkPointer(page: page)
        pointer.frame = CGRect(x: 0, y: 0, width: 320, height: 320)
        pointer.layoutIfNeeded()
        XCTAssertFalse(pointer.point(inside: CGPoint(x: 80, y: 16), with: nil))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let renderer = UIGraphicsImageRenderer(bounds: pointer.bounds, format: format)
        func ink() throws -> CGRect {
            try bounds(XCTUnwrap(renderer.image { _ in pointer.draw(pointer.bounds) }.cgImage))
        }
        pointer.begin(CGPoint(x: 40, y: 160))
        XCTAssertEqual(try ink().midX, 40, accuracy: 1)
        pointer.append(CGPoint(x: 250, y: 160))
        XCTAssertEqual(try ink().midX, 250, accuracy: 1)
        pointer.end()
        XCTAssertTrue(try ink().isNull)
        pointer.mode = .spotlight
        pointer.begin(CGPoint(x: 160, y: 160))
        let shade = try XCTUnwrap(renderer.image { _ in pointer.draw(pointer.bounds) }.cgImage)
        let center = try XCTUnwrap(shade.cropping(to: CGRect(x: 144, y: 144, width: 32, height: 32)))
        XCTAssertTrue(try bounds(center).isNull)
        XCTAssertEqual(try bounds(shade).height, 180, accuracy: 1)
        pointer.end()
        XCTAssertTrue(try ink().isNull)
        pointer.mode = .fading
        XCTAssertThrowsError(try pointer.setHoldMillis(-1))
        XCTAssertThrowsError(try pointer.setHoldMillis(10001))
        XCTAssertThrowsError(try pointer.setColorArgb(0x00123456))
        XCTAssertEqual(pointer.holdMillis, 1200)
        XCTAssertEqual(pointer.colorArgb, 0xffff304b)
        try pointer.setHoldMillis(0)
        pointer.begin(CGPoint(x: 40, y: 160))
        pointer.append(CGPoint(x: 250, y: 160))
        pointer.end()
        XCTAssertGreaterThan(try ink().width, 210)
        try await Task.sleep(nanoseconds: 650_000_000)
        XCTAssertTrue(try ink().isNull)
        pointer.begin(CGPoint(x: 40, y: 160))
        pointer.end()
        XCTAssertFalse(try ink().isNull)
        pointer.isHidden = true
        XCTAssertTrue(try ink().isNull)
    }

    @MainActor func testReplayTransportClampsStepsAndDoesNotAdvanceAfterDetach() throws {
        let empty = InkReplay(snapshot: InkSnapshot(page: page))
        XCTAssertFalse(empty.play())
        XCTAssertThrowsError(try empty.setRange(fromMillis: 0, toMillis: 0))
        let data = InkSnapshot(page: page, revision: 8, drawing: PKDrawing(strokes: [line(), line(y: 400)]))
        let replay = InkReplay(snapshot: data)
        XCTAssertFalse(replay.play())
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 480, height: 270))
        window.addSubview(replay)
        replay.frame = window.bounds
        XCTAssertEqual(replay.durationMillis, 480)
        replay.stepForward()
        XCTAssertEqual(replay.completedStrokes, 1)
        XCTAssertEqual(replay.positionMillis, 160)
        replay.stepForward()
        XCTAssertEqual(replay.completedStrokes, 2)
        replay.stepBackward()
        XCTAssertEqual(replay.positionMillis, 160)
        try replay.setRange(fromMillis: 75, toMillis: 370)
        XCTAssertThrowsError(try replay.setSpeed(.nan))
        XCTAssertThrowsError(try replay.seek(toMillis: 371))
        XCTAssertThrowsError(try replay.setRange(fromMillis: 99, toMillis: 99))
        try replay.setSpeed(0.5)
        replay.stepForward()
        XCTAssertEqual(replay.positionMillis, 160)
        replay.stepBackward()
        XCTAssertEqual(replay.positionMillis, 75)
        XCTAssertTrue(replay.play())
        replay.advance(400)
        XCTAssertFalse(replay.isPlaying)
        XCTAssertEqual(replay.positionMillis, 370)
        replay.isLooping = true
        XCTAssertTrue(replay.play())
        XCTAssertEqual(replay.positionMillis, 75)
        replay.advance(384)
        XCTAssertEqual(replay.positionMillis, 89)
        replay.removeFromSuperview()
        XCTAssertFalse(replay.isPlaying)
        replay.advance(111)
        XCTAssertEqual(replay.positionMillis, 89)
        replay.resetRange()
        XCTAssertEqual(replay.endMillis, 480)
        XCTAssertEqual(data.revision, 8)
    }

    @MainActor func testReplayConcealsMaskedInkAndKeepsTransform() throws {
        let original = line(x: 250, y: 200)
        let masked = PKStroke(ink: original.ink, path: original.path,
                              mask: UIBezierPath(rect: CGRect(x: 210, y: 100, width: 53, height: 200)))
        let moved = PKDrawing(strokes: [masked]).transformed(using: CGAffineTransform(translationX: 125, y: 90))
        let data = InkSnapshot(page: page, revision: 1, drawing: moved)
        let snapshot = try InkSnapshot.restore(page: page, data: data.draft())
        let start = ReplayFrame(snapshot: snapshot, key: .init(count: 0, scale: 1))
        XCTAssertNil(start.prefix)
        XCTAssertNil(start.active)
        let middle = ReplayFrame(snapshot: snapshot, key: .init(count: 0, scale: 1, fraction: 0.9))
        XCTAssertNil(middle.active)
        XCTAssertNil(middle.prefix)
        let end = ReplayFrame(snapshot: snapshot, key: .init(count: 1, scale: 1))
        let result = try bounds(XCTUnwrap(end.prefix?.cgImage))
        XCTAssertGreaterThan(result.minX, 360)
        XCTAssertLessThan(result.maxX, 394)
        XCTAssertEqual(result, try bounds(XCTUnwrap(snapshot.render(width: 1920, height: 1080).cgImage)))
    }

    @MainActor func testDenseReplayPausesOnResignAndDropsObsoleteFrames() async throws {
        var strokes: [PKStroke] = []
        for i in 0..<192 {
            let x = 100 + (i % 10) * 120
            let y = 60 + i * 5
            strokes.append(line(x: CGFloat(x), y: CGFloat(y)))
        }
        let data = InkSnapshot(page: page, revision: 7, drawing: PKDrawing(strokes: strokes))
        let player = InkReplay(snapshot: data)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 480, height: 270))
        window.addSubview(player)
        player.frame = window.bounds
        player.layoutIfNeeded()
        try player.setSpeed(4)
        player.isLooping = true
        XCTAssertTrue(player.play())
        NotificationCenter.default.post(name: UIApplication.willResignActiveNotification, object: nil)
        XCTAssertFalse(player.isPlaying)
        for step in (1...192).reversed() { try player.seek(toMillis: step * 320 - 160) }
        try player.seek(toMillis: player.durationMillis)
        XCTAssertEqual(player.completedStrokes, 192)
        let layer = try XCTUnwrap(player.subviews.first as? UIImageView)
        for _ in 0..<200 where layer.image == nil { try await Task.sleep(nanoseconds: 10_000_000) }
        let visible = try bounds(XCTUnwrap(layer.image?.cgImage))
        XCTAssertGreaterThan(visible.height / layer.image!.scale, 945)
        try player.seek(toMillis: 0)
        XCTAssertNil(layer.image)
        player.removeFromSuperview()
    }

    @MainActor func testLoopKeepsOnlyInkBeforeTheSelectedRange() async throws {
        let data = InkSnapshot(page: page, revision: 3,
                               drawing: PKDrawing(strokes: [line(y: 140), line(y: 460), line(y: 780)]))
        let player = InkReplay(snapshot: data)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 480, height: 270))
        window.addSubview(player)
        player.frame = window.bounds
        player.layoutIfNeeded()
        let layer = try XCTUnwrap(player.subviews.first as? UIImageView)
        try player.setRange(fromMillis: 160, toMillis: player.durationMillis)
        for _ in 0..<200 where layer.image == nil { try await Task.sleep(nanoseconds: 10_000_000) }
        let first = try XCTUnwrap(layer.image)
        player.isLooping = true
        try player.seek(toMillis: 480)
        for _ in 0..<200 where layer.image === first { try await Task.sleep(nanoseconds: 10_000_000) }
        let later = try XCTUnwrap(layer.image)
        XCTAssertGreaterThan(try bounds(XCTUnwrap(later.cgImage)).height, 50)
        XCTAssertTrue(player.play())
        // Inspect the very first frame of the new iteration, before the worker can respond.
        player.advance(player.endMillis + 1)
        player.pause()
        XCTAssertEqual(player.completedStrokes, 1)
        let visible = try XCTUnwrap(layer.image)
        XCTAssertEqual(try bounds(XCTUnwrap(visible.cgImage)), try bounds(XCTUnwrap(first.cgImage)))
        player.resetRange()
        try player.seek(toMillis: 0)
        XCTAssertNil(layer.image)
        player.removeFromSuperview()
    }

    @MainActor func testReplaySeeksToLatestFrameAfterLongStroke() async throws {
        let points = (0...20).map { i in
            PKStrokePoint(location: CGPoint(x: 160 + i * 80, y: 180), timeOffset: Double(i) / 10,
                          size: CGSize(width: 16, height: 16), opacity: 1, force: 1, azimuth: 0, altitude: .pi / 2)
        }
        let mark = PKStroke(ink: PKInk(.pen, color: .black), path: PKStrokePath(controlPoints: points, creationDate: Date()))
        let data = InkSnapshot(page: page, revision: 1, drawing: PKDrawing(strokes: [mark, line(y: 500)]))
        let replay = InkReplay(snapshot: data)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 480, height: 270))
        window.addSubview(replay)
        replay.frame = window.bounds
        replay.layoutIfNeeded()
        let partial = try XCTUnwrap(ReplayFrame.partial(mark, fraction: 0.5))
        XCTAssertEqual(partial.path.last?.location, CGPoint(x: 960, y: 180))
        XCTAssertEqual(partial.path.creationDate, mark.path.creationDate)
        XCTAssertEqual(replay.durationMillis, 2320)
        for _ in 0..<50 {
            try replay.seek(toMillis: 2320)
            try replay.seek(toMillis: 0)
        }
        try replay.seek(toMillis: 2000)
        let layer = try XCTUnwrap(replay.subviews.first as? UIImageView)
        for _ in 0..<100 where layer.image == nil { try await Task.sleep(nanoseconds: 10_000_000) }
        let visible = try bounds(XCTUnwrap(layer.image?.cgImage))
        XCTAssertLessThan(visible.maxY / layer.image!.scale, 300)
        try replay.seek(toMillis: 0)
        XCTAssertNil(layer.image)
        replay.removeFromSuperview()
        try await Task.sleep(nanoseconds: 100_000_000)
        XCTAssertNil(layer.image)
    }

    @MainActor func testReplayHandoffKeepsInkAndRestoresPartialLoopStart() async throws {
        let samples: [PKStrokePoint] = (0...40).map { i in
            let x = CGFloat(180 + min(i, 40 - i) * 60)
            let diameter: CGFloat = i > 35 ? 66 : 8
            return PKStrokePoint(location: CGPoint(x: x, y: i <= 20 ? 120 : 170),
                          timeOffset: Double(i) / 20, size: CGSize(width: diameter, height: diameter),
                          opacity: 1, force: 1, azimuth: 0, altitude: .pi / 2)
        }
        let turn = PKStroke(ink: PKInk(.pen, color: .black),
                            path: PKStrokePath(controlPoints: samples, creationDate: Date()))
        let data = InkSnapshot(page: page, revision: 0, drawing: PKDrawing(strokes: [turn, line(y: 500)]))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 960, height: 540))
        let player = InkReplay(snapshot: data)
        player.frame = window.bounds
        window.addSubview(player)
        defer { player.removeFromSuperview() }
        player.layoutIfNeeded()
        let base = try XCTUnwrap(player.subviews.first as? UIImageView)
        let active = try XCTUnwrap(player.subviews.last as? UIImageView)
        try player.setRange(fromMillis: 710, toMillis: player.durationMillis)
        for _ in 0..<200 where active.image == nil { try await Task.sleep(nanoseconds: 10_000_000) }
        let early = try XCTUnwrap(active.image)
        XCTAssertLessThan(active.frame.maxY, 72)
        XCTAssertFalse(active.isHidden)
        try player.seek(toMillis: 2000)
        // The worker has not replied yet. The partial stroke must still be visible.
        XCTAssertFalse(active.isHidden)
        XCTAssertTrue(active.image === early)
        for _ in 0..<200 where base.image == nil { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertNotNil(base.image)
        XCTAssertTrue(active.isHidden)
        player.isLooping = true
        XCTAssertTrue(player.play())
        player.advance(player.endMillis + 1)
        XCTAssertNil(base.image)
        XCTAssertFalse(active.isHidden)
        XCTAssertTrue(active.image === early)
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
        editor.penEnded(.ended)
        editor.penBegan()
        editor.penEnded(.ended)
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
        editor.penEnded(.ended)
        XCTAssertEqual(editor.committed.strokeCount, 1)
        XCTAssertEqual(editor.committed.revision, 1)
    }

    @MainActor func testCoalescedAppendsAndDetachDoNotCrossSessions() {
        let editor = InkCanvas(page: page)
        for _ in 0..<2 {
            editor.penBegan()
            editor.penEnded(.ended)
        }
        editor.drawingChanged(PKDrawing(strokes: [line(), line(y: 140)]))
        XCTAssertEqual(editor.committed.revision, 2)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 400, height: 240))
        window.addSubview(editor)
        editor.penBegan()
        editor.penEnded(.ended)
        var interruptions = 0
        editor.finish { response in
            if case .failure(.interrupted) = response { interruptions += 1 }
        }
        editor.removeFromSuperview()
        editor.drawingChanged(PKDrawing(strokes: [line(), line(), line()]))
        XCTAssertEqual(interruptions, 1)
        XCTAssertEqual(editor.lastInputIssue?.cause, .detachedBeforeConfirmation)
        XCTAssertEqual(editor.lastInputIssue?.edit, .finish)
        XCTAssertEqual(editor.committed.strokeCount, 2)
        XCTAssertTrue(editor.state.interrupted)
        editor.resumeInput()
        XCTAssertTrue(editor.state.interrupted)
        window.addSubview(editor)
        editor.resumeInput()
        XCTAssertFalse(editor.state.interrupted)
        XCTAssertEqual(editor.committed.strokeCount, 2)
    }

    @MainActor func testRecoveryPreservesConfirmedHistoryAndRejectsLateInk() throws {
        let editor = InkCanvas(page: page)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 400, height: 240))
        window.addSubview(editor)
        for i in 1...2 {
            editor.penBegan()
            editor.penEnded(.ended)
            editor.drawingChanged(PKDrawing(strokes: Array([line(), line(y: 140)].prefix(i))))
        }
        editor.undo { _ in }
        let revision = editor.committed.revision
        let old = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        let callbacks = try XCTUnwrap(old.delegate)
        editor.penBegan()
        editor.drawingChanged(PKDrawing(strokes: [line(), line(), line()]))
        XCTAssertTrue(editor.state.interrupted)
        XCTAssertEqual(editor.lastInputIssue?.cause, .unexpectedAppend)
        editor.finish { result in
            guard case .failure(.interrupted) = result else { return XCTFail("Expected interruption") }
        }
        editor.resumeInput()
        XCTAssertFalse(editor.state.interrupted)
        XCTAssertTrue(editor.state.canUndo && editor.state.canRedo)
        XCTAssertNil(old.superview)
        old.drawing = PKDrawing(strokes: [line(), line(), line()])
        callbacks.canvasViewDrawingDidChange?(old)
        editor.resumeInput()
        XCTAssertEqual(editor.committed.revision, revision)
        XCTAssertEqual(editor.committed.strokeCount, 1)
        editor.redo { XCTAssertEqual(try? $0.get().strokeCount, 2) }
        editor.penBegan()
        editor.penEnded(.ended)
        editor.drawingChanged(PKDrawing(strokes: [line(), line(), line()]))
        XCTAssertEqual(editor.committed.strokeCount, 3)
    }

    @MainActor func testSignatureResumeDoesNotSubmitAnInterruptedEdit() throws {
        let pad = SignaturePad(initial: InkSnapshot(page: page, revision: 1, drawing: PKDrawing(strokes: [line()])))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 400, height: 240))
        window.addSubview(pad)
        let resume = try XCTUnwrap(pad.subviews.compactMap { $0 as? UIButton }.first {
            $0.accessibilityIdentifier == "trattile.resume"
        })
        pad.onFinish = { _ in XCTFail("Resume must not submit a signature") }
        XCTAssertTrue(resume.isHidden)
        pad.canvas.penBegan()
        pad.canvas.drawingChanged(PKDrawing(strokes: [line(), line(), line()]))
        XCTAssertFalse(resume.isHidden)
        XCTAssertTrue(resume.isEnabled)
        XCTAssertNotNil(pad.canvas.window)
        // Swift package logic tests run without an application to dispatch target-actions.
        let action = try XCTUnwrap(resume.actions(forTarget: pad, forControlEvent: .touchUpInside)?.first)
        _ = pad.perform(NSSelectorFromString(action))
        XCTAssertTrue(resume.isHidden)
        XCTAssertFalse(pad.canvas.state.interrupted)
        XCTAssertEqual(pad.canvas.committed.revision, 1)
    }

    /// Only the contact observer reads these objects. Never inject events into UIKit.
    private final class TestContact: UITouch {
        var source: UITouch.TouchType = .direct
        var current: UITouch.Phase = .began
        override var type: UITouch.TouchType { source }
        override var phase: UITouch.Phase { current }
    }

    @MainActor func testPencilArrivalDoesNotHidePendingDirectCancellation() throws {
        let editor = InkCanvas(page: page)
        let view = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        let observer = try XCTUnwrap(view.gestureRecognizers?.compactMap { $0 as? DrawingContact }.first)
        XCTAssertEqual(observer.allowedTouchTypes, [NSNumber(value: UITouch.TouchType.direct.rawValue)])
        XCTAssertFalse(observer.cancelsTouchesInView)
        XCTAssertFalse(observer.delaysTouchesBegan || observer.delaysTouchesEnded)
        let finger = TestContact()
        let pencil = TestContact()
        pencil.source = .pencil
        observer.observe([finger])
        editor.penBegan()
        pencil.current = .regionEntered
        observer.observe([pencil])
        finger.current = .cancelled
        pencil.current = .began
        observer.observe([pencil])
        editor.penEnded(.possible, directTouchCancelled: observer.consumeCancellation())
        XCTAssertFalse(editor.state.isSettling)
        XCTAssertFalse(editor.state.canUndo)

        // The cancellation applied to the preceding contact exactly once.
        editor.penBegan()
        editor.penEnded(.possible, directTouchCancelled: observer.consumeCancellation())
        XCTAssertTrue(editor.state.isSettling)
        editor.drawingChanged(PKDrawing(strokes: [line()]))
        XCTAssertEqual(editor.committed.strokeCount, 1)
        XCTAssertFalse(editor.state.isSettling)
    }

    @MainActor func testContactObserverIgnoresLiftAndAmbiguousTouches() {
        let observer = DrawingContact(target: nil, action: nil)
        let finger = TestContact()
        observer.observe([finger])
        finger.current = .ended
        XCTAssertFalse(observer.consumeCancellation())

        finger.current = .began
        let second = TestContact()
        observer.observe([finger, second])
        finger.current = .cancelled
        second.current = .cancelled
        XCTAssertFalse(observer.consumeCancellation())
    }

    @MainActor func testSignatureIgnoresCancelledPalmBeforeFourPencilStrokes() throws {
        let pad = SignaturePad(page: page)
        let editor = pad.canvas
        let done = try XCTUnwrap(pad.subviews.flatMap { $0.subviews }
            .first { $0.accessibilityIdentifier == "trattile.done" } as? UIButton)
        var deliveries: [Int] = []
        pad.onFinish = { deliveries.append((try? $0.get().strokeCount) ?? -1) }

        editor.penBegan()
        editor.penEnded(.possible, directTouchCancelled: true)
        XCTAssertFalse(editor.state.isSettling)
        XCTAssertFalse(done.isEnabled)
        XCTAssertFalse(editor.state.canUndo)
        var strokes: [PKStroke] = []
        for i in 0..<4 {
            editor.penBegan()
            editor.penEnded(.ended)
            strokes.append(line(y: CGFloat(100 + i * 100)))
            editor.drawingChanged(PKDrawing(strokes: strokes))
        }
        XCTAssertTrue(done.isEnabled)
        let action = try XCTUnwrap(done.actions(forTarget: pad, forControlEvent: .touchUpInside)?.first)
        _ = pad.perform(NSSelectorFromString(action))
        XCTAssertEqual(deliveries, [4])
        XCTAssertEqual(editor.committed.revision, 4)
        XCTAssertNil(editor.lastInputIssue)
        XCTAssertFalse(editor.state.isSettling)
    }

    @MainActor func testCancelledPalmKeepsPriorPressureAndHistory() {
        let editor = InkCanvas(page: page)
        editor.penBegan()
        editor.penEnded(.ended)
        editor.penBegan()
        editor.penEnded(.possible, directTouchCancelled: true)
        editor.gestureCancelled()
        var deliveries: [Int] = []
        editor.finish { deliveries.append((try? $0.get().strokeCount) ?? -1) }
        XCTAssertTrue(deliveries.isEmpty)
        editor.drawingChanged(PKDrawing(strokes: [line()]))
        XCTAssertEqual(deliveries, [1])
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 0) }
        editor.penBegan()
        editor.penEnded(.possible, directTouchCancelled: true)
        XCTAssertTrue(editor.state.canRedo)
        editor.redo { XCTAssertEqual(try? $0.get().strokeCount, 1) }
        XCTAssertFalse(editor.state.isSettling)
    }

    @MainActor func testPossibleAloneAndRecognizedContactsStillWaitForInk() {
        for (phase, cancelled) in [(UIGestureRecognizer.State.possible, false), (.ended, true)] {
            let editor = InkCanvas(page: page)
            editor.penBegan()
            editor.penEnded(phase, directTouchCancelled: cancelled)
            var result: Int?
            editor.finish { result = try? $0.get().strokeCount }
            XCTAssertNil(result)
            XCTAssertTrue(editor.state.isSettling)
            editor.drawingChanged(PKDrawing(strokes: [line()]))
            XCTAssertEqual(result, 1)
        }
        let editor = InkCanvas(page: page)
        editor.penBegan()
        editor.drawingChanged(PKDrawing(strokes: [line()]))
        editor.penEnded(.possible, directTouchCancelled: true)
        XCTAssertEqual(editor.committed.strokeCount, 1)
    }

    @MainActor func testRejectedContactSettlesBeforeTheNextCommand() async throws {
        let saved = InkSnapshot(page: page, revision: 7, drawing: PKDrawing(strokes: [line()]))
        let editor = InkCanvas(initial: saved)
        let other = InkCanvas(initial: saved)
        let old = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        let native = try XCTUnwrap(other.subviews.compactMap { $0 as? PKCanvasView }.first)
        for view in [editor, other] {
            view.penBegan()
            view.penEnded(.ended)
        }
        native.delegate = nil
        native.drawing = PKDrawing(strokes: saved.drawing.strokes + [line(y: 202)])
        try await Task.sleep(nanoseconds: 3_400_000_000)
        XCTAssertTrue(other.state.isSettling)
        XCTAssertNil(other.lastInputIssue)
        XCTAssertEqual(native.drawing.strokes.count, 2)
        other.drawingChanged(native.drawing)
        XCTAssertEqual(other.committed.strokeCount, 2)
        XCTAssertFalse(editor.state.isSettling)
        XCTAssertEqual(editor.lastInputIssue?.cause, .confirmationTimeout)
        XCTAssertNil(editor.lastInputIssue?.edit)
        XCTAssertEqual(editor.lastInputIssue?.pendingCount, 1)
        XCTAssertNil(old.delegate)
        var revision: Int?
        editor.finish { revision = try? $0.get().revision }
        XCTAssertEqual(revision, 7)
        XCTAssertEqual(editor.committed.drawing, saved.drawing)
    }

    @MainActor func testClearAfterUnmatchedToolEndRemainsEditable() async throws {
        let saved = InkSnapshot(page: page, revision: 1, drawing: PKDrawing(strokes: [line()]))
        let editor = InkCanvas(initial: saved)
        let surface = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        let oldDelegate = try XCTUnwrap(surface.delegate)
        let cleared = expectation(description: "One clear response")
        editor.penBegan()
        editor.penEnded(.ended) // No drawing notification after a rejected contact.
        editor.clear { result in
            XCTAssertEqual(try? result.get().strokeCount, 0)
            cleared.fulfill()
        }
        await fulfillment(of: [cleared], timeout: 4)
        XCTAssertEqual(editor.lastInputIssue?.cause, .confirmationTimeout)
        XCTAssertEqual(editor.lastInputIssue?.edit, .clear)
        XCTAssertFalse(editor.state.interrupted)
        XCTAssertFalse(editor.state.isSettling)
        XCTAssertNil(surface.delegate)
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 1) }
        editor.penBegan()
        surface.drawing = PKDrawing(strokes: [line(), line(y: 88)])
        oldDelegate.canvasViewDrawingDidChange?(surface)
        XCTAssertFalse(editor.state.interrupted)
        editor.penEnded(.ended)
        XCTAssertTrue(editor.state.isSettling)
        editor.drawingChanged(PKDrawing(strokes: [saved.drawing.strokes[0], line(y: 420)]))
        XCTAssertEqual(editor.committed.strokeCount, 2)
    }

    @MainActor func testLateCancellationKeepsPriorPressureUpdate() {
        let editor = InkCanvas(page: page)
        editor.penBegan()
        editor.penEnded(.ended)
        editor.penBegan()
        editor.penEnded(.ended)
        var count: Int?
        editor.finish { count = try? $0.get().strokeCount }
        editor.gestureCancelled()
        editor.gestureCancelled()
        XCTAssertNil(count)
        editor.drawingChanged(PKDrawing(strokes: [line()]))
        XCTAssertEqual(count, 1)
        XCTAssertFalse(editor.state.isSettling)
    }

    @MainActor func testClearPreservesLastConfirmedStrokeForUndo() {
        let editor = InkCanvas(page: page)
        editor.penBegan()
        editor.penEnded(.ended)
        var count: Int?
        editor.clear { count = try? $0.get().strokeCount }
        XCTAssertNil(count)
        editor.drawingChanged(PKDrawing(strokes: [line()]))
        XCTAssertEqual(count, 0)
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 1) }
        editor.redo { XCTAssertEqual(try? $0.get().strokeCount, 0) }
    }

    @MainActor func testMissingFinalChangeNeverDeliversAnIncompleteSignature() async {
        let editor = InkCanvas(initial: InkSnapshot(page: page, revision: 1, drawing: PKDrawing(strokes: [line()])))
        let response = expectation(description: "Delivery interrupted exactly once")
        editor.penBegan()
        editor.penEnded(.ended)
        editor.finish { result in
            if case .failure(.interrupted) = result { response.fulfill() }
            else { XCTFail("Unconfirmed ink was delivered") }
        }
        await fulfillment(of: [response], timeout: 5)
        XCTAssertEqual(editor.lastInputIssue?.cause, .confirmationTimeout)
        XCTAssertEqual(editor.lastInputIssue?.pendingCount, 1)
        XCTAssertEqual(editor.lastInputIssue?.edit, .finish)
        XCTAssertFalse(editor.state.interrupted)
        XCTAssertFalse(editor.state.isSettling)
        XCTAssertEqual(editor.committed.strokeCount, 1)
        editor.penBegan()
        editor.penEnded(.ended)
        editor.drawingChanged(PKDrawing(strokes: [line(), line(y: 350)]))
        editor.finish { XCTAssertEqual(try? $0.get().strokeCount, 2) }
    }

    @MainActor func testPencilShortcutsFollowPreferencesAndVisibleEditor() throws {
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 640, height: 480))
        let host = UIViewController()
        window.rootViewController = host
        let editor = InkCanvas(page: page)
        host.view.addSubview(editor)
        editor.frame = host.view.bounds
        window.isHidden = false
        defer { window.isHidden = true }
        var actions: [PencilPalette.Action] = []
        let palette = PencilPalette(canvas: editor) { actions.append($0) }
        palette.handle(.ignore, at: nil)
        if #available(iOS 17.5, *) { palette.handle(.runSystemShortcut, at: nil) }
        editor.penBegan()
        palette.handle(.switchEraser, at: nil)
        editor.penEnded(.cancelled)
        editor.isHidden = true
        palette.handle(.switchEraser, at: nil)
        editor.isHidden = false
        host.view.isUserInteractionEnabled = false
        palette.handle(.switchEraser, at: nil)
        host.view.isUserInteractionEnabled = true
        XCTAssertTrue(actions.isEmpty)
        palette.handle(.switchEraser, at: nil)
        editor.tool = try InkTool(eraserDiameter: 40)
        palette.handle(.switchPrevious, at: nil)
        editor.tool = try InkTool(eraserDiameter: 48, mode: .partial)
        palette.handle(.switchEraser, at: nil)
        editor.tool = try InkTool()
        palette.handle(.switchPrevious, at: nil)
        XCTAssertEqual(palette.partialWidth, 48)
        palette.detach()
        palette.handle(.switchPrevious, at: nil)
        XCTAssertEqual(actions, [.eraser, .pen, .pen, .partial])
        editor.tool = try InkTool(eraserDiameter: 42, mode: .partial)
        let restored = PencilPalette(canvas: editor) { actions.append($0) }
        XCTAssertEqual(restored.partialWidth, 42)
        editor.tool = try InkTool()
        restored.handle(.switchEraser, at: nil)
        XCTAssertEqual(actions.last, .partial)
        restored.detach()
    }

    @MainActor func testContextualPaletteUsesThePencilHoverLocation() throws {
        guard #available(iOS 17.5, *) else { throw XCTSkip("Squeeze requires iPadOS 17.5") }
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 640, height: 480))
        let host = UIViewController()
        window.rootViewController = host
        let editor = InkCanvas(page: page)
        host.view.addSubview(editor)
        editor.frame = host.view.bounds
        window.isHidden = false
        let palette = PencilPalette(canvas: editor) { _ in XCTFail("Opening the palette must not edit ink") }
        defer { palette.detach(); window.isHidden = true }
        let tip = CGPoint(x: 145, y: 118)
        palette.handle(.showContextualPalette, at: tip)
        let popup = try XCTUnwrap(host.presentedViewController?.popoverPresentationController)
        XCTAssertTrue(popup.sourceView === editor)
        XCTAssertEqual(popup.sourceRect.origin, tip)
        XCTAssertEqual(editor.committed.revision, 0)
    }

    @MainActor func testRestoredDrawingIgnoresUnchangedEraserEventsAndPreservesRedo() throws {
        let mark = line()
        let original = PKDrawing(strokes: [mark])
        let editor = InkCanvas(initial: InkSnapshot(page: page, revision: 0, drawing: original))
        let native = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        editor.tool = try InkTool(eraserDiameter: 40, mode: .partial)
        editor.clear { XCTAssertEqual(try? $0.get().strokeCount, 0) }
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 1) }
        let revision = editor.committed.revision
        editor.drawingChanged(native.drawing)
        editor.penBegan()
        editor.drawingChanged(PKDrawing(strokes: native.drawing.strokes))
        editor.penEnded(.ended)
        XCTAssertEqual(editor.committed.revision, revision)
        XCTAssertTrue(editor.state.canRedo)
        editor.redo { XCTAssertEqual(try? $0.get().strokeCount, 0) }
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 1) }
        editor.tool = try InkTool()
        editor.penBegan()
        editor.drawingChanged(PKDrawing(strokes: native.drawing.strokes + [line(y: 430)]))
        editor.penEnded(.ended)
        XCTAssertFalse(editor.state.canRedo)
        XCTAssertFalse(editor.state.interrupted)
        XCTAssertEqual(editor.committed.strokeCount, 2)
    }

    @MainActor func testNativeEditingTracksMasksMovesAndMissesWithoutNewStrokes() throws {
        let original = line(x: 250, y: 200)
        let snapshot = InkSnapshot(page: page, revision: 0, drawing: PKDrawing(strokes: [original]))
        let editor = InkCanvas(initial: snapshot)
        editor.tool = try InkTool(eraserDiameter: 45, mode: .partial)
        editor.penBegan()
        editor.penEnded(.ended)
        XCTAssertEqual(editor.committed.revision, 0)
        XCTAssertFalse(editor.state.isSettling)
        let mask = UIBezierPath(rect: CGRect(x: 210, y: 100, width: 53, height: 200))
        let masked = PKStroke(ink: original.ink, path: original.path, mask: mask)
        editor.penBegan()
        editor.drawingChanged(PKDrawing(strokes: [masked]))
        editor.drawingChanged(PKDrawing(strokes: [masked]))
        editor.penEnded(.ended)
        XCTAssertEqual(editor.committed.revision, 1)
        XCTAssertEqual(editor.committed.strokeCount, 1)
        XCTAssertNotNil(editor.committed.drawing.strokes.first?.mask)
        let cropped = try InkSnapshot.restore(page: page, data: editor.committed.draft())
        XCTAssertNotNil(cropped.drawing.strokes.first?.mask)
        let visible = try bounds(XCTUnwrap(cropped.render(width: 1920, height: 1080).cgImage))
        XCTAssertLessThan(visible.maxX, 267)
        XCTAssertLessThan(try XCTUnwrap(cropped.inkBounds).maxX, 270)
        editor.undo { XCTAssertNil(try? $0.get().drawing.strokes.first?.mask) }
        editor.redo { XCTAssertNotNil(try? $0.get().drawing.strokes.first?.mask) }
        editor.tool = .lasso
        editor.penBegan()
        let moved = cropped.drawing.transformed(using: CGAffineTransform(translationX: 125, y: 90))
        editor.drawingChanged(moved)
        editor.penEnded(.ended)
        XCTAssertEqual(editor.committed.revision, 4)
        XCTAssertEqual(editor.committed.inkBounds!.midX - cropped.inkBounds!.midX, 125, accuracy: 1)
        editor.penBegan()
        editor.drawingChanged(PKDrawing())
        editor.penEnded(.cancelled)
        XCTAssertEqual(editor.committed.strokeCount, 1)
        XCTAssertEqual(editor.committed.revision, 4)
    }

    @MainActor func testAllAvailableInksAndLargestSignatureWidth() throws {
        for brush in InkBrush.available {
            let pen = try InkTool(penWidth: 8, argb: 0xa6445588, kind: brush)
            let native = try XCTUnwrap(pen.native as? PKInkingTool)
            XCTAssertEqual(InkTool(native: native)?.brush, brush)
            let sample = PKStroke(ink: PKInk(native.inkType, color: native.color), path: line().path)
            let drawing = PKDrawing(strokes: [sample])
            let snapshot = InkSnapshot(page: page, revision: 0, drawing: drawing)
            let restored = try InkSnapshot.restore(page: page, data: snapshot.draft())
            XCTAssertEqual(restored.drawing.strokes.first?.ink.inkType, native.inkType)
            if brush == .monoline {
                XCTAssertEqual(try restored.png(width: 960, height: 540), try snapshot.png(width: 960, height: 540))
            }
        }
        let wide = try InkPage(id: "wide", contentRevision: "1", width: 16384, height: 8192)
        let pad = SignaturePad(page: wide)
        for mode in [EraserMode.stroke, .partial] {
            let tool = InkTool.eraser(for: pad.canvas.tool, mode: mode)
            XCTAssertEqual(tool.width, 256)
            XCTAssertEqual(InkTool(native: tool.native)?.eraserMode, mode)
        }
        XCTAssertThrowsError(try InkTool(eraserDiameter: 257))
    }

    @MainActor func testGuideGeometryIsEditableAndUsesOneHistory() throws {
        let a = CGPoint(x: 80, y: 110), b = CGPoint(x: 480, y: 380)
        let editor = InkCanvas(page: page)
        let surface = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        let manager = try XCTUnwrap(surface.undoManager)
        XCTAssertFalse(manager.canUndo)
        for guide in InkGuide.allCases {
            let pen = try InkTool(penWidth: 12, argb: 0xff357ee2, guide: guide)
            editor.tool = pen
            XCTAssertNil(guide.stroke(from: a, to: a, tool: pen))
            let stroke = try XCTUnwrap(guide.stroke(from: a, to: b, tool: pen))
            editor.guideEnded(stroke)
            XCTAssertTrue(manager.canUndo)
            XCTAssertEqual(stroke.renderBounds.midX, 280, accuracy: 3)
            XCTAssertEqual(stroke.renderBounds.midY, 245, accuracy: 3)
        }
        let saved = editor.committed
        XCTAssertEqual(saved.strokeCount, 3)
        manager.undo()
        XCTAssertEqual(editor.committed.strokeCount, 2)
        XCTAssertTrue(manager.canRedo)
        manager.redo()
        XCTAssertEqual(editor.committed.strokeCount, 3)
        let reopened = try InkSnapshot.restore(page: page, data: saved.draft())
        XCTAssertEqual(reopened.strokeCount, 3)
        XCTAssertNotNil(reopened.inkBounds)
        editor.undo { XCTAssertEqual(try? $0.get().strokeCount, 2) }
        XCTAssertTrue(manager.canRedo)
        editor.clear { XCTAssertEqual(try? $0.get().strokeCount, 0) }
        XCTAssertFalse(manager.canRedo)
        manager.undo()
        XCTAssertEqual(editor.committed.strokeCount, 2)
    }

    @MainActor func testPickerItemRoutingRulerAndShortcutExclusion() throws {
        guard #available(iOS 18, *) else { throw XCTSkip("Tool items require iOS 18") }
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 640, height: 480))
        let host = UIViewController()
        window.rootViewController = host
        let editor = InkCanvas(page: page)
        host.view.addSubview(editor)
        editor.frame = host.view.bounds
        window.makeKeyAndVisible()
        var actions: [PencilPalette.Action] = []
        let shortcuts = PencilPalette(canvas: editor) { actions.append($0) }
        defer { shortcuts.detach(); window.isHidden = true }
        editor.showsSystemTools = true
        let picker = try XCTUnwrap(editor.systemTools.picker)
        XCTAssertNil(picker.stateAutosaveName)
        XCTAssertFalse(picker.showsDrawingPolicyControls)
        let surface = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        XCTAssertEqual(picker.toolItems.compactMap { $0 as? PKToolPickerInkingItem }.count, InkBrush.available.count)
        let choices = picker.toolItems.compactMap { $0 as? PKToolPickerCustomItem }
        XCTAssertEqual(choices.count, 3)
        shortcuts.handle(.switchEraser, at: nil)
        XCTAssertTrue(actions.isEmpty)
        for item in picker.toolItems {
            picker.selectedToolItem = item
            editor.systemTools.toolPickerSelectedToolItemDidChange(picker)
            if let ink = item as? PKToolPickerInkingItem {
                XCTAssertEqual(editor.tool.brush?.ink, ink.inkingTool.inkType)
            } else if item is PKToolPickerEraserItem {
                XCTAssertEqual(editor.tool.eraserMode, .partial)
            } else if item is PKToolPickerLassoItem {
                XCTAssertTrue(editor.tool.isLasso)
            } else if item is PKToolPickerCustomItem {
                XCTAssertEqual(editor.tool.guide?.rawValue, String(item.identifier.split(separator: ".").last!))
            }
        }
        picker.selectedToolItem = try XCTUnwrap(picker.toolItems.first)
        editor.systemTools.toolPickerSelectedToolItemDidChange(picker)
        picker.isRulerActive = true
        XCTAssertTrue(surface.isRulerActive)
        editor.showsSystemTools = false
        XCTAssertFalse(surface.isRulerActive)
        XCTAssertFalse(surface.isFirstResponder)
        shortcuts.handle(.switchEraser, at: nil)
        XCTAssertEqual(actions, [.partial])
        XCTAssertEqual(editor.committed.revision, 0)
    }

    @MainActor func testHistorySliderDoesNotDeliverAnUnconfirmedPreview() throws {
        let editor = InkCanvas(page: page)
        let source = HistorySlider(editor: editor)
        let button = UIButton()
        editor.enableHistorySlider(on: button)
        editor.enableHistorySlider(on: button)
        XCTAssertEqual(button.gestureRecognizers?.compactMap { $0 as? HistorySlider }.count, 1)
        for _ in 0..<4 { editor.guideEnded(line()) }
        let committed = editor.committed
        let surface = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        XCTAssertEqual(editor.beginPreview(source), -4...0)
        editor.preview(source, offset: -3)
        XCTAssertEqual(surface.drawing.strokes.count, 1)
        XCTAssertEqual(editor.committed.revision, committed.revision)
        var replies = 0
        for command in [editor.finish, editor.undo, editor.redo, editor.clear] {
            command { result in
                guard case .failure(.busy) = result else { return XCTFail("History preview must own the editor") }
                replies += 1
            }
        }
        XCTAssertEqual(replies, 4)
        XCTAssertEqual(surface.drawing.strokes.count, 1)
        XCTAssertEqual(editor.committed.revision, committed.revision)
        editor.cancelInput()
        XCTAssertEqual(surface.drawing.strokes.count, 4)
        XCTAssertEqual(editor.beginPreview(source), -4...0)
        editor.endPreview(source, offset: -3)
        XCTAssertEqual(editor.committed.strokeCount, 1)
        XCTAssertEqual(editor.beginPreview(source), -1...3)
        editor.preview(source, offset: 2)
        XCTAssertEqual(surface.drawing.strokes.count, 3)
        editor.endPreview(source, offset: 2)
        XCTAssertEqual(editor.committed.strokeCount, 3)
        XCTAssertTrue(editor.state.canRedo)
        editor.redo { XCTAssertEqual(try? $0.get().strokeCount, 4) }
    }

    @MainActor func testPickerMountsWhenActivatedBeforeWindowAttachment() throws {
        let host = UIViewController()
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 820, height: 1180))
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        let editor = InkCanvas(page: page)
        editor.showsSystemTools = true
        editor.frame = CGRect(x: 0, y: 80, width: 752, height: 423)
        let container = UIView(frame: host.view.bounds)
        container.addSubview(editor)
        host.view.addSubview(container)
        editor.layoutIfNeeded()
        let canvas = try XCTUnwrap(editor.subviews.compactMap { $0 as? PKCanvasView }.first)
        XCTAssertNotNil(editor.systemTools.picker)
        XCTAssertTrue(canvas.isFirstResponder)
        XCTAssertEqual(canvas.zoomScale, 752.0 / 1920, accuracy: 0.001)
        container.removeFromSuperview()
        XCTAssertFalse(canvas.isFirstResponder)
        host.view.addSubview(container)
        XCTAssertTrue(canvas.isFirstResponder)
    }

    @MainActor func testEraserAndCanvasHistory() throws {
        let eraser = try InkTool(eraserDiameter: 30)
        XCTAssertEqual((eraser.native as? PKEraserTool)?.eraserType, .vector)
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
