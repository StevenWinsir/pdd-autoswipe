package com.pddhelper.autoswipe.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** 内置手势测试页（2.9）：全屏画布显示无障碍手势实际落下的轨迹。 */
class GestureTestActivity : ComponentActivity() {
    private val viewModel: GestureTestViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFFE02E24))) {
                GestureTestScreen(viewModel, onBack = { finish() })
            }
        }
    }
}
