import Foundation
import Trattile

/// Host-owned, single-threaded and ephemeral. Drop the index when the owner or ink changes.
public final class InkLineIndex {
    public struct Entry: Sendable {
        public let text: String
        public let region: CGRect
    }

    public let snapshot: InkSnapshot
    private var entries = [Entry]()
    public var count: Int { entries.count }

    public init(snapshot: InkSnapshot) { self.snapshot = snapshot }

    /// Accept only explicit corrections or confirmations. Reconfirming a box replaces its text.
    public func confirm(region: CGRect, text: String) -> Bool {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let page = CGRect(x: 0, y: 0, width: snapshot.page.width, height: snapshot.page.height)
        guard (1...256).contains(value.utf16.count), !value.contains(where: \.isNewline),
              !value.unicodeScalars.contains(where: { $0.value < 32 || (127...159).contains($0.value) }),
              region.size.width >= 1, region.size.height >= 1, page.contains(region) else { return false }
        let entry = Entry(text: value, region: region)
        if let i = entries.firstIndex(where: { $0.region == region }) { entries[i] = entry }
        else if count < 64 { entries.append(entry) }
        else { return false }
        return true
    }

    /// Literal substring search. Matches locate the entire confirmed line.
    public func find(_ query: String) -> [Entry] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...256).contains(term.utf16.count) else { return [] }
        return entries.filter { $0.text.range(of: term, options: [.literal, .caseInsensitive]) != nil }
    }

    public func clear() { entries.removeAll() }
}
