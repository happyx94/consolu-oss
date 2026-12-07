package com.lulabs.consolu.edittest.unit

import com.lulabs.consolu.core.edit.LineDiff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lane ed10 (Consolu 1.0, dev-phone-vc38 「2 處變更」): DiffResult.changeBlocks — the places changed that "N changes" /
 * 「N 處變更」 counts (Review & save's result sheet), matching the editor page's `changes` field (editor_test section
 * `changes`): one line split = 1, two separate edits = 2 (one hunk or two), one block of touched lines = 1, nothing = 0.
 */
class ChangeBlocksTest {
    private fun d(old: String, new: String) = LineDiff.diff(old, new)

    @Test fun splitIsOne() {
        val r = d("alpha beta\ngamma\n", "alpha\nbeta\ngamma\n")
        assertEquals(1, r.changeBlocks); assertEquals(2, r.stats.total)
    }

    @Test fun twoPlaces() {
        val far = d("a\nb\nc\nd\ne\nf\ng\nh\ni\nj\n", "A\nb\nc\nd\ne\nf\ng\nh\ni\nJ\n")
        assertEquals(2, far.hunks.size); assertEquals(2, far.changeBlocks)
        val near = d("a\nb\nc\nd\ne\n", "A\nb\nc\nd\nE\n")
        assertEquals(1, near.hunks.size); assertEquals(2, near.changeBlocks)
    }

    @Test fun oneBlockManyLines() {
        val r = d("a\nb\nc\nd\n", "A\nB\nC\nd\n")
        assertEquals(1, r.changeBlocks); assertEquals(3, r.stats.total)
        assertEquals(1, d("a\nb\nc\n", "a\nc\n").changeBlocks)          // a removed line
        assertEquals(1, d("a\nc\n", "a\nb\nb2\nc\n").changeBlocks)      // two added lines
    }

    @Test fun zeroAndEdges() {
        val same = d("a\nb\n", "a\nb\n")
        assertTrue(same.identical); assertEquals(0, same.changeBlocks)
        assertEquals(1, d("", "x\n").changeBlocks)
        val eol = d("a\r\nb\r\n", "a\nb\n")
        assertTrue(eol.eolOnlyChange); assertEquals(1, eol.changeBlocks)
    }
}
