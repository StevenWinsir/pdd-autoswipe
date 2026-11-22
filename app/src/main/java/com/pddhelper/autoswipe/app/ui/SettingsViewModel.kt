package com.pddhelper.autoswipe.app.ui

import androidx.lifecycle.ViewModel
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.ParamProfile
import com.pddhelper.autoswipe.data.ProfileOpResult
import com.pddhelper.autoswipe.data.ProfileOps
import com.pddhelper.autoswipe.data.ProfileValidator
import com.pddhelper.autoswipe.data.ProfilesState
import com.pddhelper.autoswipe.engine.gesture.ParamError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SettingsUiState(
    val selectedId: String,
    /** 正在编辑的草稿（内置模板只读，草稿仅用于展示）。 */
    val draft: ParamProfile,
    val dirty: Boolean = false,
    /** 草稿的实时校验错误，带字段名，界面逐项标红。 */
    val errors: List<ParamError> = emptyList(),
    val message: String? = null,
)

/** 设置页逻辑：方案管理 + 草稿编辑。所有校验/规则都在纯逻辑层 [ProfileOps] / [ProfileValidator]。 */
class SettingsViewModel : ViewModel() {
    val profiles: StateFlow<ProfilesState> = AppData.profiles
    val activeId: StateFlow<String> = AppData.activeId

    private val _ui = MutableStateFlow(load(AppData.activeId.value))
    val ui: StateFlow<SettingsUiState> = _ui.asStateFlow()

    private fun load(id: String): SettingsUiState {
        val p = AppData.profiles.value.find(id) ?: AppData.profiles.value.default
        return SettingsUiState(p.id, p, errors = ProfileValidator.validate(p))
    }

    fun select(id: String) { _ui.value = load(id) }

    fun edit(draft: ParamProfile) {
        if (draft.builtIn) return
        _ui.update { it.copy(draft = draft, dirty = true, errors = ProfileValidator.validate(draft), message = null) }
    }

    fun save() = handle(ProfileOps.save(AppData.profiles.value, _ui.value.draft), "已保存") {
        _ui.update { s -> s.copy(dirty = false) }
    }

    fun copy() = handle(ProfileOps.copy(AppData.profiles.value, _ui.value.selectedId, AppData.newId()), "已复制") { r ->
        r.profile?.let { _ui.value = load(it.id).copy(message = "已复制为“${it.name}”") }
    }

    fun rename(name: String) = handle(ProfileOps.rename(AppData.profiles.value, _ui.value.selectedId, name), "已重命名") { r ->
        r.profile?.let { p -> _ui.update { it.copy(draft = it.draft.copy(name = p.name)) } }
    }

    fun delete() {
        val id = _ui.value.selectedId
        handle(ProfileOps.delete(AppData.profiles.value, id), "已删除") {
            _ui.value = load(AppData.activeId.value).copy(message = "已删除")
        }
    }

    fun setDefault() = handle(ProfileOps.setDefault(AppData.profiles.value, _ui.value.selectedId), "已设为默认方案") {}

    /** 设为当前使用（运行中也可以，下一次滑动起生效）。 */
    fun useNow() {
        AppData.selectActive(_ui.value.selectedId)
        _ui.update { it.copy(message = "已切换到“${it.draft.name}”，下一次滑动起生效") }
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }

    /** 点保存时给出具体哪一项错了（所有错误一并列出）。 */
    fun saveOrExplain() {
        val errs = _ui.value.errors
        if (errs.isNotEmpty()) {
            _ui.update { it.copy(message = "无法保存：\n" + errs.joinToString("\n") { e -> "· ${e.message}" }) }
        } else save()
    }

    private fun handle(r: ProfileOpResult, okMessage: String, onOk: (ProfileOpResult.Ok) -> Unit) {
        when (r) {
            is ProfileOpResult.Fail -> _ui.update { it.copy(message = r.message) }
            is ProfileOpResult.Ok -> {
                AppData.applyOp { r }
                onOk(r)
                _ui.update { if (it.message == null || it.message == "") it.copy(message = okMessage) else it }
            }
        }
    }
}
