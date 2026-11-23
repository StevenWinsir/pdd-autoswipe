package com.pddhelper.autoswipe.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchdogLogicTest {
    private fun eval(expect: Boolean, enabled: Boolean, connected: Boolean, active: Boolean) =
        WatchdogLogic.evaluate(expect, enabled, connected, active)

    @Test fun nothingExpectedMeansNoAlert() {
        assertNull(eval(false, false, false, false))
        assertNull(eval(false, true, true, false))
    }

    @Test fun healthyRunIsQuiet() = assertNull(eval(true, true, true, true))

    @Test fun accessibilityTurnedOffAlerts() {
        assertEquals(FaultAlert.ACCESSIBILITY_OFF, eval(true, false, false, false))
        // 进程还在但服务已不连接、设置里也没开
        assertEquals(FaultAlert.ACCESSIBILITY_OFF, eval(true, false, false, true))
    }

    @Test fun processKilledAndRestartedAlertsRunInterrupted() {
        assertEquals(FaultAlert.RUN_INTERRUPTED, eval(true, true, true, false))
    }

    @Test fun rebindingInProgressWaits() {
        // 设置里已开启、进程刚重启、服务尚未连接：等 onServiceConnected，不误报
        assertNull(eval(true, true, false, false))
    }

    @Test fun alertPostedOncePerKind() {
        assertTrue(WatchdogLogic.shouldPost(FaultAlert.ACCESSIBILITY_OFF, null))
        assertFalse(WatchdogLogic.shouldPost(FaultAlert.ACCESSIBILITY_OFF, FaultAlert.ACCESSIBILITY_OFF))
        assertTrue(WatchdogLogic.shouldPost(FaultAlert.RUN_INTERRUPTED, FaultAlert.ACCESSIBILITY_OFF))
        assertFalse(WatchdogLogic.shouldPost(null, null))
    }

    @Test fun intervalGivesAlertWithin30Seconds() {
        // 一个闹钟周期 + 系统对 setAndAllowWhileIdle 的批处理余量必须明显小于 30 秒
        assertTrue(WatchdogLogic.INTERVAL_MS <= 15_000)
    }

    @Test fun alertTextsAreFilledAndNeverPromiseAutoResume() {
        FaultAlert.entries.forEach {
            assertTrue(it.title.isNotBlank() && it.text.isNotBlank())
            assertTrue("${it} 要说明不会自动继续/需要手动开始", "手动" in it.text || "不会自动" in it.text)
        }
    }
}
