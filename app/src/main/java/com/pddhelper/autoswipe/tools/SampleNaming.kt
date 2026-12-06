package com.pddhelper.autoswipe.tools

/**
 * 场景采样的命名（第 10 轮）：采样文件的目录与文件名直接对应测试夹具的约定
 * `src/test/resources/fixtures/<规则id>/<场景>_<序号>.json`（`none_<n>` = 应认不出），
 * 导出后整个目录拷进测试资源即可当夹具，不需要任何转换。纯函数。
 */
object SampleNaming {
    private val SAFE = Regex("[^A-Za-z0-9_.\\-]")

    /** 目录/场景名只保留字母数字与 `_.-`（规则 id、场景 id 也是这个字符集），其余替换为 `_`。 */
    fun sanitize(s: String): String = SAFE.replace(s.trim(), "_").trim('_', '.').ifEmpty { "scene" }.take(48)

    /** 采样默认分组：前台 App 有规则时用规则 id，否则用包名。 */
    fun group(ruleId: String?, pkg: String?): String = sanitize(ruleId ?: pkg ?: "unknown")

    /** 场景名去掉末尾的 `_<数字>`，避免改名时序号叠加。 */
    fun sceneOf(fileName: String): String {
        val base = fileName.removeSuffix(".json")
        val tail = base.substringAfterLast('_', "")
        return if (tail.isNotEmpty() && tail.all(Char::isDigit)) base.substringBeforeLast('_') else base
    }

    /** 下一个可用的文件名：`<场景>_<n>.json`，n 从 1 开始，跳过已存在的。 */
    fun nextName(scene: String, existing: Collection<String>): String {
        val base = sanitize(scene)
        var n = 1
        while ("${base}_$n.json" in existing) n++
        return "${base}_$n.json"
    }
}
