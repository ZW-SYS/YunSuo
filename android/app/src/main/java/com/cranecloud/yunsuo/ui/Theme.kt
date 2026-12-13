package com.cranecloud.yunsuo.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cranecloud.yunsuo.data.ThemeMode

// 品牌色：靛蓝 → 青，年轻、干净
val Indigo = Color(0xFF4F46E5)
val Cyan = Color(0xFF06B6D4)
val Emerald = Color(0xFF10B981)
val Amber = Color(0xFFF59E0B)
val Rose = Color(0xFFEF4444)
val Pink = Color(0xFFEC4899)
val Violet = Color(0xFF8B5CF6)

private val Light = lightColorScheme(
    primary = Indigo, onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF), onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Cyan, secondaryContainer = Color(0xFFCFFAFE), onSecondaryContainer = Color(0xFF083344),
    tertiary = Color(0xFFDB2777), tertiaryContainer = Color(0xFFFCE7F3),
    background = Color(0xFFF7F8FC), surface = Color(0xFFF7F8FC),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F3FA),
    surfaceContainer = Color(0xFFECEEF7), surfaceContainerHigh = Color(0xFFE6E9F4),
    surfaceContainerHighest = Color(0xFFE0E3F0),
    error = Rose,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA5B4FC), onPrimary = Color(0xFF1E1B4B),
    primaryContainer = Color(0xFF3730A3), onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFF67E8F9), secondaryContainer = Color(0xFF155E75), onSecondaryContainer = Color(0xFFCFFAFE),
    tertiary = Color(0xFFF9A8D4), tertiaryContainer = Color(0xFF9D174D),
    background = Color(0xFF101117), surface = Color(0xFF101117),
    surfaceContainerLowest = Color(0xFF0B0C10), surfaceContainerLow = Color(0xFF16171F),
    surfaceContainer = Color(0xFF1B1C25), surfaceContainerHigh = Color(0xFF22232E),
    surfaceContainerHighest = Color(0xFF2A2B37),
    error = Color(0xFFF87171),
)

private val AppTypography = Typography().run {
    copy(
        headlineLarge = headlineLarge.copy(fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

val NumberStyle = TextStyle(fontWeight = FontWeight.Black, fontSize = 40.sp, letterSpacing = (-1).sp)

@Composable
fun YunsuoTheme(mode: ThemeMode, dynamic: Boolean, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val ctx = LocalContext.current
    val scheme = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = AppTypography,
        shapes = Shapes(
            small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp),
            large = RoundedCornerShape(26.dp), extraLarge = RoundedCornerShape(32.dp),
        ),
        content = content,
    )
}
