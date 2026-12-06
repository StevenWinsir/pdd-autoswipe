package com.pddhelper.autoswipe.automation.action

/**
 * 倒计时文字解析（交接书第 9 轮任务 1，纯函数）：从一段文字里读出"还剩多少秒"。
 *
 * 支持的写法（数字可为全角，单位前后可有空格）：
 * - 秒：`15s` `15 S` `15秒` `15 秒` `15″` `15sec`；带前后缀：`15秒后可领取` `还剩15秒` `剩余 15 秒` `倒计时 15s` `15s 后可关闭`
 * - 分秒：`1分30秒` `1分钟30秒` `2分钟` `1m30s` `1min`
 * - 冒号：`00:15` `0:15` `1:05` `01:02:03`（时:分:秒）
 * - 只有数字且带"倒计时/剩余/还剩/还有"等字样：`倒计时 15`
 *
 * 解析不到返回 null（调用方退化为"等到离开当前场景"）。为避免把"100金币""第2个"之类当成倒计时，
 * 只认带时间单位、冒号格式，或带倒计时字样的数字；结果上限 [MAX_S]。
 */
object CountdownParser {
    const val MAX_S = 3600

    private val COLON = Regex("""(?<!\d)(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?!\d)""")
    private val MIN_SEC = Regex("""(\d{1,3})\s*(?:分钟|分|min|m)(?:\s*(\d{1,2})\s*(?:秒钟|秒|sec|s)?)?""", RegexOption.IGNORE_CASE)
    private val SEC = Regex("""(\d{1,4})\s*(?:秒钟|秒|sec|s|″|")(?![a-z])""", RegexOption.IGNORE_CASE)
    private val HINTED = Regex("""(?:倒计时|剩余|还剩|还有|仅剩)\s*[:：]?\s*(\d{1,4})(?!\d)""")

    fun parse(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val s = normalize(raw)
        COLON.find(s)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val min = m.groupValues[2].toInt()
            val sec = m.groupValues[3].toInt()
            if (sec < 60 && (m.groupValues[1].isEmpty() || min < 60)) return cap(h * 3600 + min * 60 + sec)
        }
        MIN_SEC.find(s)?.let { m ->
            // "1m" 后面紧跟字母（如 "1more"）不算分钟
            val after = s.getOrNull(m.range.last + 1)
            if (after == null || !after.isLetter() || after.code > 0x7F) {
                val min = m.groupValues[1].toInt()
                val sec = m.groupValues[2].toIntOrNull() ?: 0
                if (sec < 60) return cap(min * 60 + sec)
            }
        }
        SEC.find(s)?.let { return cap(it.groupValues[1].toInt()) }
        HINTED.find(s)?.let { return cap(it.groupValues[1].toInt()) }
        return null
    }

    /**
     * 用规则给的正则：有捕获组时解析第 1 组（纯数字 = 秒），否则解析整个命中。
     */
    fun parse(raw: String?, regex: Regex?): Int? {
        if (raw == null) return null
        if (regex == null) return parse(raw)
        val m = regex.find(normalize(raw)) ?: return null
        val g = m.groups.drop(1).firstOrNull { it != null }?.value ?: m.value
        return g.trim().toIntOrNull()?.let(::cap) ?: parse(g)
    }

    private fun cap(v: Int): Int? = v.takeIf { it in 0..MAX_S }

    /** 全角数字/冒号转半角。 */
    private fun normalize(s: String): String = buildString(s.length) {
        for (c in s) append(
            when (c) {
                in '０'..'９' -> '0' + (c - '０')
                '：' -> ':'
                'Ｓ', 'ｓ' -> 's'
                else -> c
            },
        )
    }
}
