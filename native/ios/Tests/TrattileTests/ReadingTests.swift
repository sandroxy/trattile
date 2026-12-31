import XCTest
import PencilKit
@testable import Trattile
@testable import TrattileReading

final class ReadingTests: XCTestCase {
    private let page = try! InkPage(id: "sheet", contentRevision: "1", width: 900, height: 400)

    private func stroke(_ points: [(Int, Int)]) -> PKStroke {
        let samples = points.enumerated().map { index, p in
            PKStrokePoint(location: CGPoint(x: p.0, y: p.1), timeOffset: Double(index) / 50,
                          size: CGSize(width: 8, height: 8), opacity: 1, force: 1, azimuth: 0, altitude: .pi / 2)
        }
        return PKStroke(ink: PKInk(.pen, color: .black),
                        path: PKStrokePath(controlPoints: samples, creationDate: Date()))
    }

    private func snapshot(_ strokes: [PKStroke]) -> InkSnapshot {
        InkSnapshot(page: page, revision: 1, drawing: PKDrawing(strokes: strokes))
    }

    func testConfirmedLinesAreExplicitAndReplaceable() {
        let index = InkLineIndex(snapshot: snapshot([]))
        let rect = CGRect(x: 12, y: 5, width: 150, height: 40)
        XCTAssertFalse(index.confirm(region: rect, text: "A\nB"))
        XCTAssertFalse(index.confirm(region: rect.offsetBy(dx: -50, dy: 0), text: "A"))
        XCTAssertTrue(index.confirm(region: rect, text: "中文 ABC 2²"))
        XCTAssertEqual(index.find("abc").first?.region, rect)
        XCTAssertEqual(index.find("中文").count, 1)
        XCTAssertTrue(index.find("22").isEmpty)
        XCTAssertTrue(index.confirm(region: rect, text: "22"))
        XCTAssertTrue(index.find("中文").isEmpty)
        XCTAssertEqual(index.find("22").count, 1)
        index.clear()
        XCTAssertEqual(index.count, 0)
    }

    func testCroppedOrMaskedPathsStayPrivateAndMovesAreApplied() throws {
        let first = stroke([(20, 50), (40, 50), (70, 50), (100, 50)])
        let other = stroke([(120, 50), (140, 50), (170, 50), (200, 50)])
        let rect = CGRect(x: 0, y: 0, width: 110, height: 90)
        let ink = snapshot([first, other])
        XCTAssertEqual(try ink.renderRegion(rect).pngData(), try snapshot([first]).renderRegion(rect).pngData())
        XCTAssertThrowsError(try ink.renderRegion(rect.offsetBy(dx: -1, dy: 0)))
        XCTAssertThrowsError(try ink.renderRegion(CGRect(x: 30, y: 0, width: -10, height: 20)))
        XCTAssertThrowsError(try InkLine(snapshot: ink, region: rect.offsetBy(dx: 400, dy: 0))) {
            XCTAssertEqual($0 as? InkReadingIssue, .empty)
        }
        let masked = PKStroke(ink: first.ink, path: first.path, transform: .init(translationX: 250, y: 80),
                              mask: UIBezierPath(rect: CGRect(x: 0, y: 0, width: 60, height: 90)))
        let moved = snapshot([masked])
        let target = rect.offsetBy(dx: 250, dy: 80)
        XCTAssertThrowsError(try InkLine(snapshot: moved, region: rect))
        XCTAssertThrowsError(try InkLine(snapshot: moved, region: CGRect(x: 328, y: 100, width: 25, height: 65)))
        if #available(iOS 17, *) {
            XCTAssertNil(moved.wholeStrokes(in: target))
            XCTAssertNil(ink.wholeStrokes(in: CGRect(x: 0, y: 0, width: 45, height: 90)))
            XCTAssertEqual(ink.wholeStrokes(in: rect)?.strokes.count, 1)
        }
    }

    func testDisconnectedMarksAndTruncatedInkRequireReview() throws {
        let base = [stroke([(20, 20), (20, 110)]), stroke([(52, 65), (110, 65)]),
                    stroke([(146, 20), (146, 110)])]
        let dots = [stroke([(81, 40), (81, 41)]), stroke([(81, 90), (81, 91)])]
        let plus = snapshot(base + [stroke([(81, 40), (81, 90)])])
        let rect = CGRect(x: 0, y: 0, width: 195, height: 142)
        XCTAssertTrue(try InkLine(snapshot: snapshot(base + dots), region: rect).requiresLayoutReview)
        XCTAssertFalse(try InkLine(snapshot: plus, region: rect).requiresLayoutReview)
        XCTAssertTrue(try InkLine(snapshot: plus, region: rect.offsetBy(dx: 20, dy: 0)).requiresLayoutReview)
    }

    func testOverlappingRaisedInkRequiresReview() throws {
        // Synthetic 2²+3. The base extends under the exponent without touching it.
        let paths: [[(Int, Int)]] = [
            [(89,159), (96,144), (111,135), (129,132), (146,135), (158,146), (161,158), (155,174), (141,187), (92,229), (191,229)],
            [(167,87), (172,78), (182,73), (197,74), (206,80), (208,88), (204,97), (169,123), (221,123)],
            [(295,147), (295,215)],
            [(262,181), (328,181)],
            [(365,146), (379,136), (400,133), (418,140), (422,153), (416,167), (399,178), (385,180), (405,180), (421,187), (427,202), (421,218), (407,228), (384,228), (365,217)]
        ]
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let bounds = CGRect(x: 0, y: 0, width: 656, height: 369)
        let renderer = UIGraphicsImageRenderer(bounds: bounds, format: format)
        for width: CGFloat in [6, 3, 10] {
            for (dx, dy) in [(0, 0), (33, 0), (0, 18), (15, 32)] {
                let image = renderer.image { context in
                    UIColor.white.setFill()
                    context.fill(bounds)
                    let pen = context.cgContext
                    pen.setStrokeColor(UIColor.black.cgColor)
                    pen.setLineWidth(width)
                    pen.setLineCap(.round)
                    pen.setLineJoin(.round)
                    for (index, path) in paths.enumerated() {
                        pen.addLines(between: path.map { x, y in
                            CGPoint(x: x + (index == 1 ? dx : 0), y: y + (index == 1 ? dy : 0))
                        })
                        pen.strokePath()
                    }
                }
                XCTAssertTrue(try InkLine.crop(image).review, "width=\(width) offset=\(dx),\(dy)")
            }
        }
    }

    func testAlignedDigitsStayDistinctFromLoweredDots() throws {
        let rect = CGRect(x: 0, y: 0, width: 600, height: 155)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let renderer = UIGraphicsImageRenderer(bounds: rect, format: format)
        func sum(decimal: Bool) -> UIImage {
            renderer.image { context in
                UIColor.white.setFill()
                context.fill(rect)
                let font = UIFont.systemFont(ofSize: 90)
                ("2" as NSString).draw(at: CGPoint(x: 10, y: 20), withAttributes: [.font: font])
                ("2+3" as NSString).draw(at: CGPoint(x: 90, y: 20), withAttributes: [.font: font])
                if decimal {
                    UIColor.black.setFill()
                    context.cgContext.fillEllipse(in: CGRect(x: 72, y: 100, width: 6, height: 6))
                }
            }
        }
        XCTAssertFalse(try InkLine.crop(sum(decimal: false)).review)
        XCTAssertTrue(try InkLine.crop(sum(decimal: true)).review)
        let solid = renderer.image { context in
            UIColor.white.setFill()
            context.fill(rect)
            UIColor.black.setFill()
            context.fill(rect.insetBy(dx: 1, dy: 1))
        }
        XCTAssertFalse(try InkLine.crop(solid).review)
    }

    func testReviewRaisedCharactersAndRejectSeparateRows() throws {
        let base = stroke([(20, 20), (20, 110)])
        let raised = stroke([(60, 20), (60, 53)])
        let rect = CGRect(x: 0, y: 0, width: 220, height: 300)
        let line = try InkLine(snapshot: snapshot([base, raised]), region: rect)
        XCTAssertTrue(line.requiresLayoutReview)
        XCTAssertNil(line.drawing)
        XCTAssertThrowsError(try InkLine(snapshot: snapshot([base, stroke([(20, 180), (20, 270)])]), region: rect)) {
            XCTAssertEqual($0 as? InkReadingIssue, .multipleLines)
        }
    }

    func testVisionOnSyntheticPrintedInput() throws {
        // Control for language availability and preprocessing. Not a handwriting benchmark.
        for fixture in ["TEST 123", "中文识别", "12+3"] {
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            let image = UIGraphicsImageRenderer(size: CGSize(width: 600, height: 155), format: format).image { ctx in
                UIColor.white.setFill()
                ctx.fill(CGRect(x: 0, y: 0, width: 600, height: 155))
                (fixture as NSString).draw(at: CGPoint(x: 20, y: 16),
                    withAttributes: [.font: UIFont.systemFont(ofSize: 90), .foregroundColor: UIColor.black])
            }
            let crop = try InkLine.crop(image)
            let result = try InkReader.recognize(crop.image, languages: ["zh-Hans", "en-US"])
            XCTAssertEqual(result.candidates.first?.replacingOccurrences(of: " ", with: ""),
                           fixture.replacingOccurrences(of: " ", with: ""))
        }
    }

    func testBlankSelectionMarginsDoNotRescaleTheSameVisibleLine() throws {
        let ink = snapshot([stroke([(202, 80), (267, 166), (304, 210)]),
                            stroke([(376, 100), (390, 143), (449, 216)]),
                            stroke([(852, 90), (856, 147)])])
        let rect = CGRect(x: 102.5, y: 54.25, width: 410.5, height: 195)
        let a = try InkLine(snapshot: ink, region: rect)
        let b = try InkLine(snapshot: ink, region: CGRect(x: 0, y: 0, width: 830, height: 400))
        XCTAssertEqual(a.region, rect)
        XCTAssertEqual(a.image.pngData(), b.image.pngData())
        XCTAssertEqual(a.requiresLayoutReview, b.requiresLayoutReview)
        XCTAssertTrue(try InkLine(snapshot: ink, region: CGRect(x: 242, y: 0, width: 310, height: 380)).requiresLayoutReview)
    }

    func testSparseRetryAfterTwoEmptyReadingsAndLanguageIsolation() throws {
        let ink = snapshot([stroke([(100, 36), (103, 302)]), stroke([(610, 38), (612, 302)])])
        let line = try InkLine(snapshot: ink, region: page.rect)
        XCTAssertTrue(line.isSparse)
        let languages = ["zh-Hans", "en-US"]
        var attempts = 0
        let fallback = try InkReader.vision(line, languages: languages, includeLatinAlternatives: true) { _, tags in
            attempts += 1
            guard tags == ["en-US"] else { throw InkReadingIssue.noResult }
            return InkReading(candidates: attempts == 3 ? ["I1"] : ["11"], source: .vision, languages: tags)
        }
        XCTAssertEqual(attempts, 4)
        XCTAssertEqual(fallback.candidates, ["I1", "11"])
        XCTAssertEqual(fallback.languages, ["en-US"])
        var retries = 0
        XCTAssertThrowsError(try InkReader.vision(line, languages: languages, includeLatinAlternatives: true) { _, tags in
            if tags == ["en-US"] { retries += 1 }
            throw InkReadingIssue.noResult
        }) { XCTAssertEqual($0 as? InkReadingIssue, .noResult) }
        XCTAssertEqual(retries, 2)
        attempts = 0
        let mixed = try InkReader.vision(line, languages: languages, includeLatinAlternatives: true) { _, tags in
            attempts += 1
            return InkReading(candidates: ["中文12"], source: .vision, languages: tags)
        }
        XCTAssertEqual(attempts, 1)
        XCTAssertEqual(mixed.candidates, ["中文12"])
        attempts = 0
        let alternatives = try InkReader.vision(line, languages: languages, includeLatinAlternatives: true) { _, tags in
            attempts += 1
            let choice = ["I1", "II", "11"][attempts - 1]
            return InkReading(candidates: [choice], source: .vision, languages: tags)
        }
        XCTAssertEqual(attempts, 3)
        XCTAssertEqual(alternatives.candidates, ["I1", "II", "11"])
        XCTAssertThrowsError(try InkReader.vision(line, languages: languages, includeLatinAlternatives: true) { _, _ in
            throw InkReadingIssue.multipleLines
        }) { XCTAssertEqual($0 as? InkReadingIssue, .multipleLines) }
    }

    func testAlternativeReadings() async throws {
        let paths = [[(336,324),(336,648)],[(468,486),(708,486)],[(588,367),(588,605)],[(840,324),(840,648)]]
        let ink = InkSnapshot(page: try InkPage(id: "q", contentRevision: "1", width: 1200, height: 1080), revision: 4,
                              drawing: PKDrawing(strokes: paths.map { path in
            let points = path.map { p in PKStrokePoint(location: CGPoint(x: p.0, y: p.1), timeOffset: 0.1, size: CGSize(width: 9, height: 9), opacity: 1, force: 1, azimuth: 0, altitude: .pi/2) }
            return PKStroke(ink: PKInk(.pen, color: .init(red: 0.1, green: 0.2, blue: 0.38, alpha: 1)),
                            path: PKStrokePath(controlPoints: points, creationDate: Date()))
        }))
        let line = try InkLine(snapshot: ink, region: CGRect(x: 144, y: 173, width: 864, height: 616))
        let original = try await InkReader.read(line)
        let checked = try await InkReader.read(line, includeLatinAlternatives: true)
        XCTAssertEqual(checked.candidates.first, original.candidates.first)
        XCTAssertTrue(checked.candidates.contains("1+1"))
    }

    func testPenExamples() async throws {
        let mixed = snapshot([
            stroke([(24,44),(27,105)]), stroke([(24,44),(124,42),(124,43),(123,102)]),
            stroke([(27,99),(123,98)]), stroke([(73,14),(72,138)]),
            stroke([(220,13),(231,32)]), stroke([(162,48),(283,44)]),
            stroke([(254,46),(240,80),(215,108),(188,126),(163,134)]),
            stroke([(190,60),(211,90),(246,118),(280,134)])
        ])
        func two(_ x: Int) -> PKStroke {
            stroke([(x,52),(x+12,37),(x+31,33),(x+47,39),(x+54,54),(x+50,70),(x+35,88),
                    (x,121),(x,121),(x+57,121)])
        }
        let pair = snapshot([two(12), two(96)])
        let decimal = snapshot([two(12), stroke([(88,120),(88,121)]), two(111)])
        var texts = [String]()
        for sample in [mixed, pair, decimal] {
            let line = try InkLine(snapshot: sample, region: CGRect(x: 0, y: 0, width: 315, height: 155))
            texts.append(try await InkReader.read(line).candidates.first?.replacingOccurrences(of: " ", with: "") ?? "")
            if texts.count == 3 { XCTAssertTrue(line.requiresLayoutReview) }
        }
        XCTAssertEqual(texts, ["中文", "22", "2.2"])
    }

    func testRealStrokeRequest() async throws {
        let ink = snapshot([stroke([(50, 65), (80, 35), (80, 36), (80, 160)]),
                            stroke([(120, 100), (210, 100)]), stroke([(165, 53), (165, 148)]),
                            stroke([(245, 65), (275, 35), (275, 36), (275, 160)])])
        let line = try InkLine(snapshot: ink, region: CGRect(x: 10, y: 0, width: 310, height: 205))
        let result = try await InkReader.read(line)
        XCTAssertEqual(result.candidates.first?.replacingOccurrences(of: " ", with: ""), "1+1")
    }
}
