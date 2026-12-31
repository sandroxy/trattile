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
        let result: InkReading
        do { result = try recognize(line.image, languages: languages) }
        catch InkReadingIssue.noResult where line.image.size.height > 180 {
            try Task.checkCancellation()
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
            result = try recognize(reduced, languages: languages)
        }
        try Task.checkCancellation()
        // A mixed-language request can mistake separated symbols for a single ideograph.
        // Keep its first choice intact. Only add independently detected options for review.
        guard includeLatinAlternatives, line.isSparse, languages.contains("en-US"),
              line.image.size.height > 180, line.image.size.width <= 10 * line.image.size.height else { return result }
        for radius in 1...2 {
            try Task.checkCancellation()
            let emphasized = emphasizingFineInk(line.image, radius: radius)
            do {
                let extra = try recognize(emphasized, languages: ["en-US"])
                try Task.checkCancellation()
                var values = [result.candidates[0]]
                for candidate in extra.candidates + result.candidates where !values.contains(candidate) && values.count < 3 {
                    values.append(candidate)
                }
                return InkReading(candidates: values, source: .vision, languages: languages)
            } catch InkReadingIssue.noResult { continue }
              catch is InkReadingIssue { break }
        }
        try Task.checkCancellation()
        return result
    }

    /// Downsample once with a bounded diamond-shaped dilation. No segmentation or substitution.
    private static func emphasizingFineInk(_ image: UIImage, radius: Int) -> UIImage {
        let width = Int(120 * image.size.width / image.size.height)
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
                    image.draw(in: CGRect(x: 16 + dx, y: 16 + dy, width: max(1, width), height: 120),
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
