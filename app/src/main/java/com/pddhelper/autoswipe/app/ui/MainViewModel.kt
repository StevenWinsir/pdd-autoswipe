package com.pddhelper.autoswipe.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val checker = PermissionChecker(app)

    private val _permissions = MutableStateFlow(checker.snapshot())
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    /** 全局状态机状态，主界面只读订阅。 */
    val runState: StateFlow<RunState> = RunStateHub.state

    fun refresh() {
        _permissions.value = checker.snapshot()
    }
}
