package com.pddhelper.autoswipe.rules

import android.content.Context

/** 一组已加载的规则 + 加载失败的文件及原因。 */
data class RuleSet(val rules: List<Rule>, val failures: Map<String, List<RuleIssue>> = emptyMap()) {
    fun byId(id: String): Rule? = rules.firstOrNull { it.id == id }

    /**
     * 按前台包名选规则（第 7 轮的"只跑当前 App"）：先找明确列出该包名的规则，再退回通配规则（`*`）。
     * 通配规则是否适用由 [eligibleForWildcard] 决定（v1.1 守卫的"视频 App"判定：非本应用/桌面/系统界面）。
     */
    fun select(pkg: String?, eligibleForWildcard: Boolean): Rule? {
        if (pkg == null) return null
        return rules.firstOrNull { !it.isWildcard && pkg in it.packages }
            ?: if (eligibleForWildcard) rules.firstOrNull { it.isWildcard } else null
    }
}

/**
 * 规则库（交接书 2.4 / 3）。第 7 轮只有内置规则（`assets/rules/` 目录下的 JSON）；
 * 用户导入（`files/rules/`）在第 10 轮加入。解析逻辑是纯函数 [parseAll]，JVM 可测。
 */
object RuleRepository {
    const val ASSET_DIR = "rules"

    /** 内置规则 id。 */
    const val ANY_VIDEO = "builtin.any_video"
    const val PDD_VIDEO = "builtin.pdd_video"

    /** 以 `_` 开头的文件（如第 8 轮的 `_global_popups.json`）不是 App 规则。 */
    fun isRuleFile(name: String) = name.endsWith(".json") && !name.startsWith("_")

    /** @param sources 文件名 → 文本。同 id 规则只保留第一份，重复的记为失败。 */
    fun parseAll(sources: Map<String, String>, ctx: RuleContext = RuleContext()): RuleSet {
        val rules = mutableListOf<Rule>()
        val failures = linkedMapOf<String, List<RuleIssue>>()
        for ((name, text) in sources.toSortedMap()) {
            if (!isRuleFile(name)) continue
            when (val r = RuleParser.parse(text, ctx)) {
                is RuleParseResult.Ok ->
                    if (rules.any { it.id == r.rule.id }) failures[name] = listOf(RuleIssue("id", "规则 id 与已加载的规则重复：${r.rule.id}"))
                    else rules += r.rule
                is RuleParseResult.Failed -> failures[name] = r.errors
            }
        }
        return RuleSet(rules, failures)
    }

    /** 读取 APK 内置规则（不需要任何权限，不联网）。 */
    fun loadBuiltin(context: Context, ctx: RuleContext = RuleContext()): RuleSet {
        val am = context.assets
        val names = am.list(ASSET_DIR).orEmpty().filter(::isRuleFile)
        val sources = names.associateWith { n -> am.open("$ASSET_DIR/$n").bufferedReader(Charsets.UTF_8).use { it.readText() } }
        return parseAll(sources, ctx)
    }
}
