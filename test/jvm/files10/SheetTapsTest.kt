package com.lulabs.consolu.files10test

import com.lulabs.consolu.ui.files.model.SheetTaps
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** files10 (dev-emu-vc35 N4): which file-sheet taps count (FileSheet.choose). */
class SheetTapsTest {
    private val enter = 280L

    @Test fun aTapDuringTheEnterAnimationIsIgnored() {
        assertFalse(SheetTaps.accept(1_000 + 120, 1_000, enter, false, false, true))
        assertFalse(SheetTaps.accept(1_000 + 279, 1_000, enter, false, false, true))
    }
    @Test fun aTapAfterItCounts() {
        assertTrue(SheetTaps.accept(1_000 + 280, 1_000, enter, false, false, true))
        assertTrue(SheetTaps.accept(1_000 + 5_000, 1_000, enter, false, false, true))
    }
    @Test fun animationsOffMeansAtOnce() = assertTrue(SheetTaps.accept(1_000 + 10, 1_000, enter, true, false, true))
    @Test fun unknownOpenTimeIsNotBlocked() = assertTrue(SheetTaps.accept(50, 0, enter, false, false, true))
    @Test fun onlyTheFirstActionRuns() = assertFalse(SheetTaps.accept(9_000, 1_000, enter, false, true, true))
    @Test fun notWhileClosing() = assertFalse(SheetTaps.accept(9_000, 1_000, enter, false, false, false))
}
