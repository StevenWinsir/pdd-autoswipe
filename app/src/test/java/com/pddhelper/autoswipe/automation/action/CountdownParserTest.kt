package com.pddhelper.autoswipe.automation.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 倒计时解析（第 9 轮验收：至少 10 种写法；解析失败返回 null，由调用方退化为 waitUntil）。 */
class CountdownParserTest {

    @Test fun `common countdown spellings are parsed`() {
        val cases = mapOf(
            "15s" to 15, "15 s" to 15, "15S" to 15, "15秒" to 15, "15 秒" to 15, "15″" to 15, "15sec" to 15,
            "00:15" to 15, "0:15" to 15, "1:05" to 65, "00:02:03" to 123, "01:00:00" to 3600,
            "15秒后可领取" to 15, "还剩15秒" to 15, "剩余 15 秒" to 15, "倒计时 15s" to 15, "15s 后可关闭" to 15,
            "广告 30s" to 30, "１５秒" to 15, "倒计时：12" to 12, "还有8秒可获得奖励" to 8,
            "1分30秒" to 90, "1分钟30秒" to 90, "2分钟" to 120, "1m30s" to 90, "5秒钟" to 5,
        )
        for ((text, secs) in cases) assertEquals(text, secs, CountdownParser.parse(text))
        assert(cases.size >= 10)
    }

    @Test fun `texts without a time unit are not countdowns`() {
        for (t in listOf(null, "", "看广告赚金币", "得100金币", "第2个视频", "3/10", "已领取奖励", "100积分", "版本 12.3")) {
            assertNull(t.toString(), CountdownParser.parse(t))
        }
    }

    @Test fun `values beyond an hour are rejected`() {
        assertNull(CountdownParser.parse("5000秒"))
        assertNull(CountdownParser.parse("90分钟"))
        assertNull(CountdownParser.parse("01:02:03"))
    }

    @Test fun `a rule regex with a capture group reads the group`() {
        val re = Regex("(\\d+)\\s*[sS秒]")
        assertEquals(15, CountdownParser.parse("15s后可领取奖励", re))
        assertEquals(7, CountdownParser.parse("剩余 7 秒", re))
        assertNull(CountdownParser.parse("看广告赚金币", re))
        // 没有捕获组：解析整个命中
        assertEquals(65, CountdownParser.parse("还剩 01:05", Regex("\\d+:\\d+")))
    }
}
