package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Eye
import com.composables.icons.lucide.EyeOff
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R

/**
 * 带可见性切换与强度提示的密码输入框。
 *
 * 强度只是粗略提示，按长度与字符种类给出，不追求精确评分：
 * 少于 6 位为弱，8 位以上且同时含数字与字母为强，10 位以上直接满分。
 *
 * @param password 当前密码文本
 * @param onPasswordChange 文本变化回调
 */
@Composable
fun EnhancedPasswordInput(
    password: String,
    onPasswordChange: (String) -> Unit,
) {
    var passwordVisible by remember { mutableStateOf(false) }

    val strength = remember(password) { evaluatePasswordStrength(password) }

    // 强度条颜色跟随主题（#187）：
    // 写死 Color.Red/Yellow/Green 时，深色主题下 Yellow 压浅底基本看不清，
    // 也不满足对比度要求。改用 Material3 的语义色槽。
    val scheme = MaterialTheme.colorScheme
    val strengthColor by animateColorAsState(
        targetValue =
            when {
                strength <= 0.3f -> scheme.error
                strength <= 0.6f -> scheme.tertiary
                else -> scheme.primary
            },
        label = "strength_color",
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.label_enter_password)) },
            singleLine = true,
            // 必须声明密码输入类型：VisualTransformation 只改**显示**（圆点），
            // 不改 IME 看到的 inputType。不声明时输入法把这一栏当普通文本域处理，
            // 会做联想、会把刚输入的内容**学习进个人词库** —— 一个保管密码的应用不能这样。
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
            visualTransformation =
                if (passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
            trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(
                        imageVector =
                            if (passwordVisible) {
                                Lucide.Eye
                            } else {
                                Lucide.EyeOff
                            },
                        contentDescription =
                            stringResource(
                                if (passwordVisible) R.string.cd_password_hide else R.string.cd_password_show,
                            ),
                    )
                }
            },
        )

        Spacer(modifier = Modifier.height(8.dp))

        LinearProgressIndicator(
            progress = { strength },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(4.dp),
            color = strengthColor,
            trackColor = strengthColor.copy(alpha = 0.2f),
        )

        Text(
            text =
                when {
                    strength == 0f -> ""
                    strength <= 0.3f -> stringResource(R.string.strength_weak_desc)
                    strength <= 0.6f -> stringResource(R.string.strength_medium_desc)
                    else -> stringResource(R.string.strength_strong_desc)
                },
            style = MaterialTheme.typography.labelSmall,
            color = strengthColor,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * 密码强度评分（0f..1f），供 UI 上色与文案使用。
 *
 * 判定顺序必须「先长度、后字符种类」：
 * 旧顺序把「含字母+数字」放在「长度 ≥ 10」之前，于是 20 位字母数字混合密码
 * 永远只得到 0.8（显示「中」），而 10 位纯字母反而满分 —— 越安全被判得越低。
 *
 * 同时弱密码不得被高估：8 位单一字符类（aaaaaaaa）不能因为「够 8 位」就变绿，
 * 必须真的有字符种类多样性。
 *
 * 声明为 internal 供纯 JVM 单测直接验证评分规则（UI 只做上色）。
 */
internal fun evaluatePasswordStrength(password: String): Float {
    if (password.isEmpty()) return 0f
    if (password.length < 6) return 0.3f
    // 数的是**类别**（小写 / 大写 / 数字 / 符号），不是去重字符数 ——
    // 用 toSet().size 会把 abcdefgh 这种 8 个不同小写字母判成 0.7（绿色「强」），
    // 那等于把弱密码高估，比原来的 bug 更糟。
    val classes =
        listOf(
            password.any { it.isLowerCase() },
            password.any { it.isUpperCase() },
            password.any { it.isDigit() },
            password.any { !it.isLetterOrDigit() },
        ).count { it }
    // 类别多样性必须参与评分（#186）：
    // 旧实现「长度 ≥ 10 直接满分」，于是 aaaaaaaaaa 被显示成「强」，
    // classes 分支对 10 位以上的密码根本不参与计算。
    // 现在：长且多类别才是满分；长但单一类别最多 0.5（中）。
    // 判定规则（#186）：
    // - 单一字符类（全是小写/全是数字…）：最多 0.5，永远到不了「强」的门槛 0.6。
    //   旧实现「长度 ≥ 10 直接满分」，于是 aaaaaaaaaa 被显示成「强」。
    // - 两类字符：长度 ≥ 10 才给满分（10 位字母数字混合确实够强），
    //   8–9 位给 0.8（「中偏好」）。
    // - 三类及以上：直接满分。
    return when {
        classes >= 3 -> 1f
        classes == 2 && password.length >= 10 -> 1f
        classes == 2 -> 0.8f
        else -> 0.5f
    }
}
