package com.sandrox.trattile.math

import org.junit.Assert.assertEquals
import org.junit.Test

class ArithmeticTest {
    @Test fun sharedContract() {
        val stream = requireNotNull(javaClass.getResourceAsStream("/arithmetic.tsv"))
        val cases = stream.bufferedReader().use { it.readLines() }
        check(cases.size >= 50)
        cases.forEachIndexed { index, line ->
            val (expression, expected) = line.split('\t')
            val actual = try {
                InkArithmetic.evaluate(expression)
            } catch (error: MathFailure) {
                "!" + error.issue.name.lowercase().replace("_", "")
            }
            assertEquals("Example " + (index + 1), expected.lowercase(), actual)
        }
    }

    @Test fun identitiesAndPrecedence() {
        for (i in -30..30) for (j in 1..31) {
            assertEquals(i.toString(), InkArithmetic.evaluate("$i/$j*$j"))
            assertEquals((i + 2 * j).toString(), InkArithmetic.evaluate("$i+$j*2"))
        }
    }
}
