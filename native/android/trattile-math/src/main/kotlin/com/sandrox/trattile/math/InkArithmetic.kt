package com.sandrox.trattile.math

import java.math.BigInteger

enum class MathIssue { EMPTY, INCOMPLETE, SYNTAX, AMBIGUOUS, UNSUPPORTED, EQUATION, ZERO_DIVISOR, LIMIT }

class MathFailure(val issue: MathIssue) : Exception(issue.name)

/** Exact arithmetic on a confirmed expression. Never run unreviewed recognition output. */
object InkArithmetic {
    @JvmStatic
    @Throws(MathFailure::class)
    fun evaluate(expression: String): String {
        if (expression.length > 256) fail(MathIssue.LIMIT)
        return Parser(expression.map(::symbol).joinToString("")).evaluate()
    }

    private fun symbol(c: Char): Char = when (c) {
        in '０'..'９' -> '0' + (c - '０')
        '＋' -> '+'
        '−', '－' -> '-'
        '×', '＊' -> '*'
        '÷', '／' -> '/'
        '（' -> '('
        '）' -> ')'
        '．' -> '.'
        '＝' -> '='
        '　' -> ' '
        in '0'..'9', '+', '-', '*', '/', '.', '(', ')', '=', ' ' -> c
        'x', 'X', 'O', 'o', 'l', 'I', 'S', 'B', ',', '，', '·' -> fail(MathIssue.AMBIGUOUS)
        else -> fail(MathIssue.UNSUPPORTED)
    }

    private class Parser(private val source: String) {
        private var index = 0
        private var tokens = 0
        private var operations = 0
        private fun token() { if (++tokens > 64) fail(MathIssue.LIMIT) }
        private fun peek(): Char? {
            while (source.getOrNull(index) == ' ') index++
            return source.getOrNull(index)
        }
        private fun take(c: Char): Boolean {
            if (peek() != c) return false
            index++
            token()
            return true
        }
        fun evaluate(): String {
            if (peek() == null) fail(MathIssue.EMPTY)
            val result = sum(0)
            if (take('=') && peek() != null) fail(MathIssue.EQUATION)
            if (peek() != null) fail(MathIssue.SYNTAX)
            if (operations == 0) fail(MathIssue.INCOMPLETE)
            return result.display()
        }

        private fun sum(depth: Int): Fraction {
            var value = product(depth)
            while (true) {
                val sign = when {
                    take('+') -> 1
                    take('-') -> -1
                    else -> return value
                }
                operations++
                value = value.add(product(depth), sign)
            }
        }

        private fun product(depth: Int): Fraction {
            var value = factor(depth)
            while (true) {
                val divide = when {
                    take('*') -> false
                    take('/') -> true
                    else -> return value
                }
                operations++
                value = value.combine(factor(depth), divide)
            }
        }

        private fun factor(depth: Int): Fraction {
            val minus = take('-')
            if (!minus) take('+')
            val value = if (take('(')) {
                if (depth >= 8) fail(MathIssue.LIMIT)
                val inner = sum(depth + 1)
                if (!take(')')) fail(if (peek() == null) MathIssue.INCOMPLETE else MathIssue.SYNTAX)
                inner
            } else number()
            return if (minus) Fraction(-value.n, value.d) else value
        }

        private fun number(): Fraction {
            val first = peek() ?: fail(MathIssue.INCOMPLETE)
            if (first == '=') fail(MathIssue.INCOMPLETE)
            if (first !in '0'..'9') fail(MathIssue.SYNTAX)
            token()
            var n = 0L
            var digits = 0
            var places = 0
            var d = 1L
            var dot = false
            while (index < source.length) {
                val c = source[index]
                if (c == '.' && !dot) dot = true
                else if (c in '0'..'9') {
                    if (++digits > 12 || (dot && ++places > 8)) fail(MathIssue.LIMIT)
                    n = 10 * n + (c - '0')
                    if (dot) d *= 10
                } else break
                index++
            }
            if (dot && places == 0) fail(MathIssue.INCOMPLETE)
            val divisor = gcd(n, d)
            return Fraction(n / divisor, d / divisor)
        }
    }

    private fun fail(reason: MathIssue): Nothing = throw MathFailure(reason)
    private fun gcd(a: Long, b: Long): Long {
        var x = kotlin.math.abs(a)
        var y = kotlin.math.abs(b)
        while (y != 0L) {
            val next = x % y
            x = y
            y = next
        }
        return x
    }

    private fun checked(value: BigInteger): Long {
        if (value.abs().bitLength() > 63) fail(MathIssue.LIMIT)
        return value.toLong()
    }

    private fun mul(a: Long, b: Long) = checked(BigInteger.valueOf(a) * BigInteger.valueOf(b))

    private class Fraction(val n: Long, val d: Long) {
        fun add(other: Fraction, sign: Int): Fraction {
            val common = gcd(d, other.d)
            val left = mul(n, other.d / common)
            val right = mul(other.n, d / common)
            val total = checked(BigInteger.valueOf(left) + BigInteger.valueOf(sign * right))
            val reduce = gcd(total, common)
            return Fraction(total / reduce, mul(d / common, other.d / reduce))
        }

        fun combine(other: Fraction, divide: Boolean): Fraction {
            if (divide && other.n == 0L) fail(MathIssue.ZERO_DIVISOR)
            val a = if (divide) other.d else other.n
            val b = if (divide) other.n else other.d
            val g = gcd(n, b)
            val h = gcd(a, d)
            val top = mul(n / g, a / h)
            val bottom = mul(d / h, b / g)
            return if (bottom < 0) Fraction(-top, -bottom) else Fraction(top, bottom)
        }

        fun display(): String {
            if (d == 1L) return n.toString()
            val abs = BigInteger.valueOf(n).abs()
            val denominator = BigInteger.valueOf(d)
            var remainder = abs % denominator
            val decimal = StringBuilder(if (n < 0) "-" else "").append(abs / denominator).append('.')
            repeat(12) {
                val next = (remainder * BigInteger.TEN).divideAndRemainder(denominator)
                decimal.append(next[0])
                remainder = next[1]
                if (remainder.signum() == 0) return decimal.toString()
            }
            return "$n/$d"
        }
    }
}
