package com.pddhelper.autoswipe.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowPickerTest {
    private val pdd = "com.xunmeng.pinduoduo"

    @Test fun findsTargetEvenWhenActiveWindowIsLauncher() {
        // 活动窗口(*)停在桌面手势层，但拼多多已是最上层应用窗口
        val wins = listOf(
            WinLite(3, 30, "com.android.systemui"),
            WinLite(1, 20, pdd),
            WinLite(1, 10, "com.miui.home", active = true),
        )
        assertEquals(1, WindowPicker.pickTarget(wins, pdd))
    }

    @Test fun ignoresNonApplicationWindows() {
        val wins = listOf(WinLite(3, 30, pdd), WinLite(4, 25, pdd))
        assertNull(WindowPicker.pickTarget(wins, pdd))
    }

    @Test fun launcherOnTopMeansNotFoundOnlyIfTargetAbsent() {
        assertNull(WindowPicker.pickTarget(listOf(WinLite(1, 20, "com.miui.home")), pdd))
        // 目标在桌面之下仍被找到（用户主动采集时可接受；运行时守卫不走这条路）
        assertEquals(1, WindowPicker.pickTarget(listOf(WinLite(1, 20, "com.miui.home"), WinLite(1, 10, pdd)), pdd))
    }

    @Test fun usesLayerNotListOrder() {
        val wins = listOf(WinLite(1, 5, pdd), WinLite(1, 9, pdd))
        assertEquals(1, WindowPicker.pickTarget(wins, pdd))
    }

    @Test fun emptyOrUnknownPackages() {
        assertNull(WindowPicker.pickTarget(emptyList(), pdd))
        assertNull(WindowPicker.pickTarget(listOf(WinLite(1, 1, null)), pdd))
    }

    @Test fun summaryListsWindowsTopFirst() {
        val s = WindowPicker.summary(listOf(WinLite(1, 10, "com.miui.home", true), WinLite(3, 30, "com.android.systemui")))
        assertTrue(s.startsWith("系统:com.android.systemui"))
        assertTrue(s.contains("应用:com.miui.home*"))
        assertEquals("（取不到窗口列表）", WindowPicker.summary(emptyList()))
    }
}
