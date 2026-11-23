package com.pddhelper.autoswipe.app.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import java.util.Locale

/**
 * 精确数值输入框（滑块不好调出 1.5、2.5 这类精确值时用）。
 * 文本独立于数值保存：输入过程中（如 "0." "1.5"）不会被格式化打断；解析成功才回调，解析失败保持上一个有效值并标红。
 */
@Composable
fun NumberField(
    label: String,
    value: Double,
    decimals: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onValue: (Double) -> Unit,
) {
    fun fmt(v: Double) = String.format(Locale.US, "%.${decimals}f", v)
    var text by remember { mutableStateOf(fmt(value)) }
    // 外部数值变化（如滑块拖动、切换方案）时同步文本；但文本已表示同一数值时不改动
    LaunchedEffect(value) { if (parse(text) != value) text = fmt(value) }
    val bad = parse(text) == null
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t
            parse(t)?.let(onValue)
        },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = bad,
        supportingText = if (bad) ({ Text("请输入数字", color = MaterialTheme.colorScheme.error) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}

/** 宽容解析：接受逗号小数点与首尾空白；空串、"-"、"." 之类无效。 */
internal fun parse(t: String): Double? = t.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
