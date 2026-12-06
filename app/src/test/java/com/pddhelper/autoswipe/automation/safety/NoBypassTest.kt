package com.pddhelper.autoswipe.automation.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * "所有点击必须经过 ClickSafety"（交接书第 8 轮任务 2 / 第 8 节）的自动化代码评审：扫描 main 源码，
 * 确认节点点击（`performAction` / `ACTION_CLICK`）只有执行器里的一处，且只有 ClickSafety 能签发点击许可。
 * 新增点击路径时这个测试会失败，提醒补对应的拦截单测。
 */
class NoBypassTest {
    private val src = File("src/main/java")

    /** 去掉注释（行注释与 KDoc/块注释里的行）后的代码行。 */
    private fun codeLines(f: File): List<String> {
        var inBlock = false
        return f.readLines().mapNotNull { raw ->
            var l = raw.trim()
            if (inBlock) { if ("*/" in l) { inBlock = false; l = l.substringAfter("*/") } else return@mapNotNull null }
            if (l.startsWith("/*")) { if ("*/" !in l) inBlock = true; return@mapNotNull null }
            l.substringBefore("//").takeIf { it.isNotBlank() }
        }
    }

    private fun usages(token: String): Map<String, Int> = src.walkTopDown().filter { it.extension == "kt" }
        .associate { it.name to codeLines(it).count { l -> token in l } }.filterValues { it > 0 }

    @Test fun `node clicks only happen in the actuator, for approved taps`() {
        assertTrue(src.isDirectory)
        assertEquals(mapOf("AccessibilityActuator.kt" to 1), usages("ACTION_CLICK"))
        assertEquals(mapOf("AccessibilityActuator.kt" to 1), usages("performAction("))
    }

    @Test fun `only ClickSafety can issue an ApprovedTap`() {
        assertEquals(mapOf("ClickSafety.kt" to 1), usages("OptIn(ClickSafetyInternal"))
        assertEquals(mapOf("ClickSafety.kt" to 1), usages("ApprovedTap("))
    }

    @Test fun `gestures are only dispatched through the single dispatcher`() {
        assertEquals(mapOf("GestureDispatcher.kt" to 1), usages("dispatchGesture("))
    }
}
