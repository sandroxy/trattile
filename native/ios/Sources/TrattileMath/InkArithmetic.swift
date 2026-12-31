public enum MathIssue: Error, Equatable, Sendable {
    case empty, incomplete, syntax, ambiguous, unsupported, equation, zeroDivisor, limit
}

/// Exact arithmetic on a confirmed expression. Never run unreviewed recognition output.
public enum InkArithmetic {
    public static func evaluate(_ expression: String) throws -> String {
        guard expression.utf16.prefix(257).count <= 256 else { throw MathIssue.limit }
        var parser = Parser(source: try expression.unicodeScalars.map(symbol))
        return try parser.evaluate()
    }

    private static func symbol(_ c: Unicode.Scalar) throws -> UInt8 {
        switch c {
        case "０"..."９": return UInt8(c.value - 0xff10 + 48)
        case "＋": return 43
        case "−", "－": return 45
        case "×", "＊": return 42
        case "÷", "／": return 47
        case "（": return 40
        case "）": return 41
        case "．": return 46
        case "＝": return 61
        case "　": return 32
        case "0"..."9", "+", "-", "*", "/", ".", "(", ")", "=", " ": return UInt8(c.value)
        case "x", "X", "O", "o", "l", "I", "S", "B", ",", "，", "·": throw MathIssue.ambiguous
        default: throw MathIssue.unsupported
        }
    }

    private struct Parser {
        let source: [UInt8]
        var index = 0
        var tokens = 0
        var operations = 0

        mutating func token() throws {
            tokens += 1
            if tokens > 64 { throw MathIssue.limit }
        }

        mutating func peek() -> UInt8? {
            while index < source.count && source[index] == 32 { index += 1 }
            return index < source.count ? source[index] : nil
        }

        mutating func take(_ c: Unicode.Scalar) throws -> Bool {
            guard peek() == UInt8(c.value) else { return false }
            index += 1
            try token()
            return true
        }

        mutating func evaluate() throws -> String {
            guard peek() != nil else { throw MathIssue.empty }
            let result = try sum(0)
            if try take("="), peek() != nil { throw MathIssue.equation }
            if peek() != nil { throw MathIssue.syntax }
            guard operations > 0 else { throw MathIssue.incomplete }
            return result.display()
        }

        mutating func sum(_ depth: Int) throws -> Fraction {
            var value = try product(depth)
            while true {
                let sign: Int64
                if try take("+") { sign = 1 }
                else if try take("-") { sign = -1 }
                else { return value }
                operations += 1
                value = try value.add(product(depth), sign: sign)
            }
        }

        mutating func product(_ depth: Int) throws -> Fraction {
            var value = try factor(depth)
            while true {
                let divide: Bool
                if try take("*") { divide = false }
                else if try take("/") { divide = true }
                else { return value }
                operations += 1
                value = try value.combine(factor(depth), divide: divide)
            }
        }

        mutating func factor(_ depth: Int) throws -> Fraction {
            let minus = try take("-")
            if !minus { _ = try take("+") }
            let value: Fraction
            if try take("(") {
                guard depth < 8 else { throw MathIssue.limit }
                value = try sum(depth + 1)
                guard try take(")") else { throw peek() == nil ? MathIssue.incomplete : MathIssue.syntax }
            } else {
                value = try number()
            }
            return minus ? Fraction(n: -value.n, d: value.d) : value
        }

        mutating func number() throws -> Fraction {
            guard let first = peek(), first != 61 else { throw MathIssue.incomplete }
            guard (48...57).contains(first) else { throw MathIssue.syntax }
            try token()
            var n: Int64 = 0, d: Int64 = 1
            var digits = 0, places = 0
            var dot = false
            while index < source.count {
                let c = source[index]
                if c == 46 && !dot {
                    dot = true
                } else if (48...57).contains(c) {
                    digits += 1
                    if dot { places += 1 }
                    guard digits <= 12, places <= 8 else { throw MathIssue.limit }
                    n = 10 * n + Int64(c - 48)
                    if dot { d *= 10 }
                } else { break }
                index += 1
            }
            if dot && places == 0 { throw MathIssue.incomplete }
            let divisor = gcd(n, d)
            return Fraction(n: n / divisor, d: d / divisor)
        }
    }

    private static func gcd(_ a: Int64, _ b: Int64) -> Int64 {
        var x = abs(a), y = abs(b)
        while y != 0 { (x, y) = (y, x % y) }
        return x
    }

    private static func checked(_ pair: (partialValue: Int64, overflow: Bool)) throws -> Int64 {
        guard !pair.overflow, pair.partialValue != .min else { throw MathIssue.limit }
        return pair.partialValue
    }

    private static func mul(_ a: Int64, _ b: Int64) throws -> Int64 {
        try checked(a.multipliedReportingOverflow(by: b))
    }

    private struct Fraction {
        let n: Int64
        let d: Int64

        func add(_ other: Fraction, sign: Int64) throws -> Fraction {
            let common = gcd(d, other.d)
            let left = try mul(n, other.d / common)
            let right = try mul(other.n, d / common)
            let total = try checked(left.addingReportingOverflow(sign * right))
            let reduce = gcd(total, common)
            return try Fraction(n: total / reduce, d: mul(d / common, other.d / reduce))
        }

        func combine(_ other: Fraction, divide: Bool) throws -> Fraction {
            if divide && other.n == 0 { throw MathIssue.zeroDivisor }
            let a = divide ? other.d : other.n
            let b = divide ? other.n : other.d
            let g = gcd(n, b), h = gcd(a, d)
            let top = try mul(n / g, a / h)
            let bottom = try mul(d / h, b / g)
            return bottom < 0 ? Fraction(n: -top, d: -bottom) : Fraction(n: top, d: bottom)
        }

        func display() -> String {
            if d == 1 { return String(n) }
            let numerator = n.magnitude
            let denominator = UInt64(d)
            var remainder = numerator % denominator
            var decimal = (n < 0 ? "-" : "") + String(numerator / denominator) + "."
            for _ in 0..<12 {
                let next = denominator.dividingFullWidth(remainder.multipliedFullWidth(by: 10))
                decimal += String(next.quotient)
                remainder = next.remainder
                if remainder == 0 { return decimal }
            }
            return "\(n)/\(d)"
        }
    }
}
