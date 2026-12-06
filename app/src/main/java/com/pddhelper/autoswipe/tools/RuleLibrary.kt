package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleContext
import com.pddhelper.autoswipe.rules.RuleIssue
import com.pddhelper.autoswipe.rules.RuleParseResult
import com.pddhelper.autoswipe.rules.RuleParser

/**
 * 规则管理的纯逻辑（第 10 轮，交接书 2.9 "规则导入导出"）：导入前校验、与已有规则的 id/版本比较。
 * 文件读写在 Android 侧（`rules/UserRuleStore`）。
 */
object RuleLibrary {

    /** 已有的同 id 规则。 */
    data class Existing(val builtin: Boolean, val version: String) {
        fun describe(newVersion: String): String {
            val where = if (builtin) "内置规则" else "已导入的规则"
            val cmp = compareVersions(newVersion, version)
            return when {
                cmp > 0 -> "将覆盖$where（版本 $version → $newVersion，更新）"
                cmp == 0 -> "将覆盖$where（版本相同：$version）"
                else -> "将用较旧的版本覆盖$where（$version → $newVersion）"
            }
        }
    }

    sealed interface ImportCheck {
        /** 校验没通过：[errors] 一次性列出全部问题（带字段路径）。 */
        data class Invalid(val errors: List<RuleIssue>, val warnings: List<RuleIssue>) : ImportCheck

        /** 可以导入；[existing] 非空 = 会覆盖同 id 的规则（需要用户确认）。 */
        data class Ok(val rule: Rule, val warnings: List<RuleIssue>, val existing: Existing?) : ImportCheck
    }

    /**
     * @param builtin 内置规则 id → 版本；@param user 已导入规则 id → 版本。
     * 同 id 的导入规则会**遮住**内置规则（删除导入的那份即恢复内置）。
     */
    fun check(text: String, ctx: RuleContext, builtin: Map<String, String>, user: Map<String, String>): ImportCheck =
        when (val r = RuleParser.parse(text.removePrefix("\uFEFF").trim(), ctx)) {
            is RuleParseResult.Failed -> ImportCheck.Invalid(r.errors, r.warnings)
            is RuleParseResult.Ok -> {
                val id = r.rule.id
                val existing = user[id]?.let { Existing(false, it) } ?: builtin[id]?.let { Existing(true, it) }
                ImportCheck.Ok(r.rule, r.warnings, existing)
            }
        }

    /**
     * 版本比较：按非字母数字字符切段，两段都是数字时按数值比，否则按字符串比；段数不同时缺的段视为 0。
     * `2026.12.05` < `2026.12.10`，`1.9` < `1.10`。
     */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        val pb = b.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { "0" }
            val y = pb.getOrElse(i) { "0" }
            val nx = x.toBigIntegerOrNull()
            val ny = y.toBigIntegerOrNull()
            val c = if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
            if (c != 0) return c.coerceIn(-1, 1)
        }
        return 0
    }

    /** 导入规则的文件名：`<id>.json`（id 只含字母数字与 `_.-`，由校验器保证）。 */
    fun fileName(ruleId: String): String = "$ruleId.json"

    /** 错误清单的显示文字：每行一条，带序号与字段路径。 */
    fun formatIssues(errors: List<RuleIssue>): String = errors.withIndex().joinToString("\n") { (i, e) -> "${i + 1}. $e" }
}
