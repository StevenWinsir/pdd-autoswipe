package com.pddhelper.autoswipe.engine

import com.pddhelper.autoswipe.engine.gesture.AreaChooser
import com.pddhelper.autoswipe.engine.gesture.IntBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AreaChooserTest {
    private val usable = IntBox(0, 80, 720, 1500)

    @Test fun usesActiveAppWindowWhenItIsRoughlyFullScreen() {
        assertEquals(IntBox(0, 80, 720, 1500), AreaChooser.choose(usable, IntBox(0, 0, 720, 1600)))
    }

    @Test fun fallsBackToUsableWhenActiveWindowMissing() {
        assertEquals(usable, AreaChooser.choose(usable, null))
        assertEquals(usable, AreaChooser.choose(usable, IntBox(0, 0, 0, 0)))
    }

    @Test fun smallPopupWindowDoesNotShrinkTheSwipeArea() {
        // 弹窗/小窗成了“活动窗口”：不能按它算手势区域（会得到横向/过小区域 → 无法生成手势）
        assertEquals(usable, AreaChooser.choose(usable, IntBox(60, 500, 660, 900)))
        assertEquals(usable, AreaChooser.choose(usable, IntBox(0, 1200, 720, 1500)))
    }

    @Test fun nonOverlappingWindowFallsBack() {
        assertEquals(usable, AreaChooser.choose(usable, IntBox(800, 0, 900, 100)))
    }

    @Test fun emptyUsableMeansUnknown() {
        assertNull(AreaChooser.choose(IntBox(0, 0, 0, 0), null))
    }
}
