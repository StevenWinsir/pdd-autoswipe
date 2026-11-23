package com.pddhelper.autoswipe.app

import com.pddhelper.autoswipe.app.ui.parse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParseTest {
    @Test fun parsesDecimalsAndCommas() {
        assertEquals(1.5, parse("1.5")!!, 0.0)
        assertEquals(2.5, parse(" 2,5 ")!!, 0.0)
        assertEquals(0.0, parse("0.")!!, 0.0)
        assertEquals(3.0, parse("3")!!, 0.0)
    }

    @Test fun rejectsNonNumbers() {
        assertNull(parse("")); assertNull(parse("-")); assertNull(parse(".")); assertNull(parse("abc")); assertNull(parse("NaN")); assertNull(parse("Infinity"))
    }
}
