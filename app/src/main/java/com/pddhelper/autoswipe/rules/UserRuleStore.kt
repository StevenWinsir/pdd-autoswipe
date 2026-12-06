package com.pddhelper.autoswipe.rules

import android.content.Context
import com.pddhelper.autoswipe.tools.RuleLibrary
import java.io.File

/**
 * 用户导入的规则（第 10 轮，交接书 2.4 / 2.9）：存放在**应用私有目录** `files/rules/<id>.json`，
 * 不需要任何存储权限；只能从本机文件或剪贴板导入，没有网络下发。
 * 写入前一律先过 [RuleParser] 校验（由调用方用 [RuleLibrary.check] 完成），这里只做文件读写。
 */
object UserRuleStore {
    private const val DIR = "rules"

    private fun dir(context: Context) = File(context.applicationContext.filesDir, DIR)

    /** 文件名 → 文本。 */
    fun sources(context: Context): Map<String, String> =
        dir(context).listFiles()?.filter { RuleRepository.isRuleFile(it.name) }?.sortedBy { it.name }
            ?.associate { it.name to it.readText(Charsets.UTF_8) }.orEmpty()

    /** 保存（覆盖同 id）。[text] 必须已通过校验。 */
    fun save(context: Context, ruleId: String, text: String) {
        val d = dir(context)
        d.mkdirs()
        val tmp = File(d, ".tmp-" + RuleLibrary.fileName(ruleId))
        tmp.writeText(text, Charsets.UTF_8)
        val target = File(d, RuleLibrary.fileName(ruleId))
        if (!tmp.renameTo(target)) { target.writeText(text, Charsets.UTF_8); tmp.delete() }
    }

    fun read(context: Context, ruleId: String): String? =
        File(dir(context), RuleLibrary.fileName(ruleId)).takeIf { it.exists() }?.readText(Charsets.UTF_8)

    /** 删除导入的规则（若它遮住了同 id 的内置规则，内置规则随之恢复）。 */
    fun delete(context: Context, ruleId: String): Boolean = File(dir(context), RuleLibrary.fileName(ruleId)).delete()
}
