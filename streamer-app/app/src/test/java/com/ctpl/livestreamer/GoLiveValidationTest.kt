package com.ctpl.livestreamer

import com.ctpl.livestreamer.ui.GoLiveError
import com.ctpl.livestreamer.ui.validateGoLive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GoLiveValidationTest {
    @Test fun blankName_isNameMissing() {
        assertEquals(GoLiveError.NAME_MISSING, validateGoLive("   ", "Title"))
        assertEquals(GoLiveError.NAME_MISSING, validateGoLive("", "Title"))
    }

    @Test fun blankTitle_isTitleMissing() {
        assertEquals(GoLiveError.TITLE_MISSING, validateGoLive("Name", " \t "))
    }

    @Test fun limitsMatchApi() {
        assertNull(validateGoLive("a".repeat(50), "t"))
        assertEquals(GoLiveError.NAME_TOO_LONG, validateGoLive("a".repeat(51), "t"))
        assertNull(validateGoLive("n", "b".repeat(100)))
        assertEquals(GoLiveError.TITLE_TOO_LONG, validateGoLive("n", "b".repeat(101)))
        // Counted by code points, as the API counts characters: an emoji is one, not two.
        val emoji = "😀"
        assertNull(validateGoLive(emoji.repeat(50), "t"))
        assertEquals(GoLiveError.NAME_TOO_LONG, validateGoLive(emoji.repeat(51), "t"))
        // Spaces around the text do not count.
        assertNull(validateGoLive("  " + "a".repeat(50) + "  ", "t"))
    }

    @Test fun validInput_isNull() {
        assertNull(validateGoLive("Mr. Sharma", "Maths: Class 10"))
    }
}
