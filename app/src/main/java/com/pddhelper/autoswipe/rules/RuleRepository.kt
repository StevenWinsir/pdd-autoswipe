package com.pddhelper.autoswipe.rules

import android.content.Context

/**
 * 一组已加载的规则 + 加载失败的文件及原因；[globalPopups] 是全局弹窗库（2.6 第 2 层），
 * [globalPopupIssues] 非空 = 弹窗库文件有错（此时库为空，不确定就不用）。
 */
data class RuleSet(
    val rules: List<Rule>,
    val failures: Map<String, List<RuleIssue>> = emptyMap(),
    val globalPopups: List<PopupRule> = emptyList(),
    val globalPopupIssues: List<RuleIssue> = emptyList(),
    /** 用户导入的规则 id（第 10 轮）：放在 [rules] 最前面，同 id 时遮住内置规则。 */
    val userIds: Set<String> = emptySet(),
    /** 被同 id 导入规则遮住的内置规则 id → 版本（删掉导入的那份即恢复）。 */
    val shadowed: Map<String, String> = emptyMap(),
) {
    fun isUser(rule: Rule): Boolean = rule.id in userIds

    fun byId(id: String): Rule? = rules.firstOrNull { it.id == id }

    /**
     * 按前台包名选规则（第 7 轮的"只跑当前 App"）：先找明确列出该包名的规则，再退回通配规则（`*`）。
     * 通配规则是否适用由 [eligibleForWildcard] 决定（v1.1 守卫的"视频 App"判定：非本应用/桌面/系统界面）。
     * [enabled] = 规则是否启用（会点击的规则默认停用，用户在主界面打开；停用时该 App 退回通配规则，即 v1.1 的上滑）。
     */
    fun select(pkg: String?, eligibleForWildcard: Boolean, enabled: (Rule) -> Boolean = { true }): Rule? {
        if (pkg == null) return null
        return rules.firstOrNull { !it.isWildcard && pkg in it.packages && enabled(it) }
            ?: if (eligibleForWildcard) rules.firstOrNull { it.isWildcard && enabled(it) } else null
    }

    /** 需要用户手动启用的规则（会点击的规则，第 9 轮；第 10 轮起还有全部导入的规则）。 */
    val optIn: List<Rule> get() = rules.filter { it.canClick || isUser(it) }
}

/**
 * 规则库（交接书 2.4 / 3）：内置规则（`assets/rules/` 目录下的 JSON）+ 第 10 轮起用户导入的规则
 * （应用私有目录 `files/rules/`，见 `UserRuleStore`）。解析逻辑是纯函数 [parseAll] / [parseLayered]，JVM 可测。
 */
object RuleRepository {
    const val ASSET_DIR = "rules"

    /** 内置规则 id。 */
    const val ANY_VIDEO = "builtin.any_video"
    const val PDD_VIDEO = "builtin.pdd_video"

    /** 全局弹窗库文件（第 8 轮）。 */
    const val GLOBAL_POPUPS_FILE = "_global_popups.json"

    /** 以 `_` 开头的文件（如 [GLOBAL_POPUPS_FILE]）不是 App 规则。 */
    fun isRuleFile(name: String) = name.endsWith(".json") && !name.startsWith("_")

    /** @param sources 文件名 → 文本。同 id 规则只保留第一份，重复的记为失败。 */
    fun parseAll(sources: Map<String, String>, ctx: RuleContext = RuleContext()): RuleSet {
        val rules = mutableListOf<Rule>()
        val failures = linkedMapOf<String, List<RuleIssue>>()
        val global = sources[GLOBAL_POPUPS_FILE]?.let { RuleParser.parseGlobalPopups(it, ctx) }
        for ((name, text) in sources.toSortedMap()) {
            if (!isRuleFile(name)) continue
            when (val r = RuleParser.parse(text, ctx)) {
                is RuleParseResult.Ok ->
                    if (rules.any { it.id == r.rule.id }) failures[name] = listOf(RuleIssue("id", "规则 id 与已加载的规则重复：${r.rule.id}"))
                    else rules += r.rule
                is RuleParseResult.Failed -> failures[name] = r.errors
            }
        }
        return RuleSet(rules, failures, global?.popups.orEmpty(), global?.errors.orEmpty())
    }

    /**
     * 内置 + 导入（第 10 轮）：导入的规则排在前面（同一个包名优先用导入的规则），同 id 的导入规则遮住内置规则。
     * 导入规则的失败记在 `user/<文件名>` 下，不影响内置规则加载；全局弹窗库只来自内置。
     */
    fun parseLayered(builtin: Map<String, String>, user: Map<String, String>, ctx: RuleContext = RuleContext()): RuleSet {
        val b = parseAll(builtin, ctx)
        val u = parseAll(user.filterKeys(::isRuleFile), ctx)
        val userIds = u.rules.map { it.id }.toSet()
        val shadowed = b.rules.filter { it.id in userIds }.associate { it.id to it.version }
        return RuleSet(
            rules = u.rules + b.rules.filter { it.id !in userIds },
            failures = b.failures + u.failures.mapKeys { "user/${it.key}" },
            globalPopups = b.globalPopups,
            globalPopupIssues = b.globalPopupIssues,
            userIds = userIds,
            shadowed = shadowed,
        )
    }

    /** APK 内置规则的源文本（文件名 → 文本）。 */
    fun builtinSources(context: Context): Map<String, String> {
        val am = context.assets
        val names = am.list(ASSET_DIR).orEmpty().filter { isRuleFile(it) || it == GLOBAL_POPUPS_FILE }
        return names.associateWith { n -> am.open("$ASSET_DIR/$n").bufferedReader(Charsets.UTF_8).use { it.readText() } }
    }

    /** 读取 APK 内置规则（不需要任何权限，不联网）。 */
    fun loadBuiltin(context: Context, ctx: RuleContext = RuleContext()): RuleSet = parseAll(builtinSources(context), ctx)

    /** 内置 + 导入的全部规则。 */
    fun loadAll(context: Context, ctx: RuleContext = RuleContext()): RuleSet =
        parseLayered(builtinSources(context), UserRuleStore.sources(context), ctx)
}
