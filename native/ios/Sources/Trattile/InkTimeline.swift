import PencilKit

/// Endpoints are exact seek targets. The gap belongs to the following stroke.
struct InkTimeline {
    private var ends = [Int]()
    var duration: Int { ends.last ?? 0 }

    init(_ snapshot: InkSnapshot) {
        for stroke in snapshot.drawing.strokes {
            let elapsed = stroke.mask == nil ? stroke.path.last?.timeOffset ?? 0 : 0
            let millis = elapsed.isFinite ? Int((min(86400, max(0, elapsed)) * 1000).rounded()) : 0
            ends.append(start(ends.count) + max(160, millis))
        }
    }

    func start(_ index: Int) -> Int { index == 0 ? 0 : ends[index - 1] + 160 }
    func end(_ index: Int) -> Int { ends[index] }

    func completed(_ position: Int) -> Int {
        var low = 0, high = ends.count
        while low < high {
            let mid = (low + high) / 2
            if ends[mid] <= position { low = mid + 1 } else { high = mid }
        }
        return low
    }

    func previous(_ position: Int) -> Int {
        let i = completed(position - 1)
        return i > 0 ? ends[i - 1] : 0
    }

    func next(_ position: Int) -> Int {
        let i = completed(position)
        return i < ends.count ? ends[i] : duration
    }
}
