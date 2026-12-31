import Vision
import PencilKit
import Trattile

/// An explicitly requested transcription. No automatic conversion, clipboard or storage.
public struct InkReading: Sendable {
    public enum Source: Sendable { case vision, pencilKit }
    public let candidates: [String]
    public let source: Source
    public let languages: [String]
}

public enum InkReader {
    /// Use preferred language tags. Image-only is the default even on systems with a stroke engine.
    public static func read(_ line: InkLine, languages: [String] = ["zh-Hans", "en-US"],
                            includeLatinAlternatives: Bool = false) async throws -> InkReading {
        try Task.checkCancellation()
        guard !languages.isEmpty, languages.count <= 8 else { throw InkReadingIssue.unavailable }
        #if compiler(>=6.4)
        if #available(iOS 27, *), let drawing = line.drawing {
            let preferred = languages.map { Locale.Language(identifier: $0) }
            let supported = PKStrokeRecognizer.supportedLanguages
            let active = preferred.filter { lang in
                supported.contains(lang) || supported.contains {
                    $0.languageCode == lang.languageCode && $0.script == lang.script
                }
            }
            if active.count == preferred.count {
                let engine = PKStrokeRecognizer(preferredLanguages: preferred)
                await engine.updateDrawing(drawing)
                try Task.checkCancellation()
                if let text = await engine.recognizedText()?.trimmingCharacters(in: .whitespacesAndNewlines),
                   !text.isEmpty {
                    try Task.checkCancellation()
                    guard !text.contains(where: \.isNewline) else { throw InkReadingIssue.multipleLines }
                    return InkReading(candidates: [text], source: .pencilKit, languages: languages)
                }
            }
        }
        #endif
        return try vision(line, languages: languages, includeLatinAlternatives: includeLatinAlternatives,
                          recognize: recognize)
    }

    static func vision(_ line: InkLine, languages: [String], includeLatinAlternatives: Bool,
                       recognize: (UIImage, [String]) throws -> InkReading) throws -> InkReading {
        func attempt(_ image: UIImage) throws -> InkReading? {
            try Task.checkCancellation()
            do { return try recognize(image, languages) }
            catch InkReadingIssue.noResult { return nil }
        }
        var result = try attempt(line.image)
        if result == nil && line.image.size.height > 180 {
            // Large, sparse handwriting can miss Vision's line detector. Retry one smaller
            // copy of exactly the same region, only if there was no candidate at all.
            let size = CGSize(width: max(1, (line.image.size.width * 120 / line.image.size.height).rounded(.down)),
                              height: 120)
            let format = UIGraphicsImageRendererFormat()
            format.opaque = true
            format.scale = 1
            let reduced = UIGraphicsImageRenderer(size: size, format: format).image { context in
                context.cgContext.interpolationQuality = .high
                line.image.draw(in: CGRect(origin: .zero, size: size))
            }
            result = try attempt(reduced)
        }
        try Task.checkCancellation()
        let primary = result?.candidates.first
        let han = primary?.unicodeScalars.filter { (0x3400...0x9fff).contains($0.value) }.count ?? 0
        // A Latin-only pass over Chinese can invent a numerical expression.
        // Keep single-glyph ambiguity eligible for the symbol pass (e.g. a plus).
        guard includeLatinAlternatives, line.isSparse, languages.contains("en-US"), han < 2,
              line.image.size.height > 180, line.image.size.width <= 10 * line.image.size.height else {
            guard let result else { throw InkReadingIssue.noResult }
            return result
        }
        var values = primary.map { [$0] } ?? []
        for radius in 1...2 {
            try Task.checkCancellation()
            let emphasized = emphasizingFineInk(line.image, radius: radius)
            do {
                let extra = try recognize(emphasized, ["en-US"])
                try Task.checkCancellation()
                if result == nil { result = extra }
                for candidate in extra.candidates where !values.contains(candidate) && values.count < 3 {
                    values.append(candidate)
                }
                if values.count == 3 { break }
            } catch InkReadingIssue.noResult { continue }
              catch let issue as InkReadingIssue {
                guard result != nil else { throw issue }
                break
            }
        }
        try Task.checkCancellation()
        guard let result else { throw InkReadingIssue.noResult }
        for candidate in result.candidates where !values.contains(candidate) && values.count < 3 {
            values.append(candidate)
        }
        return InkReading(candidates: values, source: .vision, languages: result.languages)
    }

    /// Downsample once with a bounded diamond-shaped dilation. No segmentation or substitution.
    private static func emphasizingFineInk(_ image: UIImage, radius: Int) -> UIImage {
        // Give narrow, sparse groups more horizontal separation in the optional
        // pass. The displayed crop and the primary reading are unchanged.
        let aspect = image.size.width / image.size.height
        let separation = aspect < 2 ? 1 + CGFloat(radius) * 0.1 : 1
        let width = max(1, Int(120 * aspect * separation))
        let size = CGSize(width: width + 32, height: 152)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            UIColor.white.setFill()
            context.fill(CGRect(origin: .zero, size: size))
            context.cgContext.interpolationQuality = .high
            for dx in (-radius)...radius {
                for dy in (-radius)...radius where abs(dx) + abs(dy) <= radius {
                    image.draw(in: CGRect(x: 16 + dx, y: 16 + dy, width: width, height: 120),
                               blendMode: .darken, alpha: 1)
                }
            }
        }
    }

    static func recognize(_ image: UIImage, languages: [String]) throws -> InkReading {
        guard let cg = image.cgImage else { throw InkReadingIssue.unavailable }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = false
        do {
            let supported = try request.supportedRecognitionLanguages()
            guard languages.allSatisfy(supported.contains) else { throw InkReadingIssue.unavailable }
            request.recognitionLanguages = languages
            try VNImageRequestHandler(cgImage: cg).perform([request])
        } catch { throw InkReadingIssue.unavailable }
        guard let observations = request.results, !observations.isEmpty else { throw InkReadingIssue.noResult }
        // Never guess how to join independently detected fragments or lines.
        guard observations.count == 1 else { throw InkReadingIssue.multipleLines }
        let choices = observations[0].topCandidates(3).map {
            $0.string.trimmingCharacters(in: .whitespacesAndNewlines)
        }.filter { !$0.isEmpty && !$0.contains(where: \.isNewline) }
        guard !choices.isEmpty else { throw InkReadingIssue.noResult }
        return InkReading(candidates: choices, source: .vision, languages: languages)
    }
}
