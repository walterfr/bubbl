package com.bubbl.reader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SpreadsTest {

    private fun assertSpreadsEqual(expected: List<IntArray>, actual: List<IntArray>) {
        assertEquals("quantidade de spreads", expected.size, actual.size)
        for (i in expected.indices) {
            assertArrayEquals("spread[$i]", expected[i], actual[i])
        }
    }

    @Test fun noShiftPairsConsecutivePages() {
        val spreads = Spreads.build(listOf(false, false, false, false), shift = false)
        assertSpreadsEqual(
            listOf(intArrayOf(0, 1), intArrayOf(2, 3)),
            spreads
        )
    }

    @Test fun shiftIsolatesCoverPageZero() {
        val spreads = Spreads.build(listOf(false, false, false, false), shift = true)
        assertSpreadsEqual(
            listOf(intArrayOf(0), intArrayOf(1, 2), intArrayOf(3)),
            spreads
        )
    }

    @Test fun widePagesAlwaysAlone() {
        // Página larga no meio impede o par anterior e força página 1 sozinha
        val spreads = Spreads.build(
            listOf(false, false, true, false, false, true),
            shift = false
        )
        assertSpreadsEqual(
            listOf(intArrayOf(0, 1), intArrayOf(2), intArrayOf(3, 4), intArrayOf(5)),
            spreads
        )

        val spreadsBeforeWide = Spreads.build(
            listOf(false, true, false, false),
            shift = false
        )
        assertSpreadsEqual(
            listOf(intArrayOf(0), intArrayOf(1), intArrayOf(2, 3)),
            spreadsBeforeWide
        )
    }

    @Test fun oddPageCountsLeaveTrailingSingle() {
        val noShift = Spreads.build(listOf(false, false, false), shift = false)
        assertSpreadsEqual(listOf(intArrayOf(0, 1), intArrayOf(2)), noShift)

        val withShift = Spreads.build(listOf(false, false, false), shift = true)
        assertSpreadsEqual(listOf(intArrayOf(0), intArrayOf(1, 2)), withShift)
    }

    @Test fun emptyInputProducesEmptySpreads() {
        val spreads = Spreads.build(emptyList(), shift = true)
        assertEquals(0, spreads.size)
        assertEquals(0, Spreads.spreadIndexOf(0, spreads))
        assertEquals(0, Spreads.firstPageOf(0, spreads))
    }

    @Test fun roundTripPageAndSpreadIndices() {
        val configs = listOf(
            listOf(false, false, false, false, false),
            listOf(false, true, false, false, true, false),
            listOf(true, false, false, true, false)
        )
        for (isWide in configs) {
            for (shift in listOf(false, true)) {
                val spreads = Spreads.build(isWide, shift)
                // Toda página mapeia para um spread que realmente a contém
                for (page in isWide.indices) {
                    val si = Spreads.spreadIndexOf(page, spreads)
                    assert(page in spreads[si]) {
                        "page=$page não está em spread[$si] (${spreads[si].contentToString()})"
                    }
                }
                // Round trip spread -> firstPage -> spread para todo spread
                for (si in spreads.indices) {
                    val first = Spreads.firstPageOf(si, spreads)
                    assertEquals(spreads[si][0], first)
                    assertEquals(si, Spreads.spreadIndexOf(first, spreads))
                }
            }
        }
    }
}
