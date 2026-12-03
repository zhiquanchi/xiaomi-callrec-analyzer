package com.zeerd.real_timetranscriptionapp.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = androidx.compose.ui.graphics.Color.White,
    primaryContainer = androidx.compose.ui.graphics.Color(0xFFE4E7FF),
    onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFF1A2260),
    secondary = BrandTeal,
    onSecondary = androidx.compose.ui.graphics.Color.White,
    secondaryContainer = androidx.compose.ui.graphics.Color(0xFFD9F5F1),
    onSecondaryContainer = androidx.compose.ui.graphics.Color(0xFF00332F),
    tertiary = BrandOrange,
    onTertiary = androidx.compose.ui.graphics.Color.White,
    tertiaryContainer = androidx.compose.ui.graphics.Color(0xFFFFE6D5),
    onTertiaryContainer = androidx.compose.ui.graphics.Color(0xFF3D1B00),
    background = BackgroundLight,
    onBackground = OnSurfaceLight,
    surface = SurfaceLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = OutlineLight,
    error = ErrorRed
)

private val DarkColors = darkColorScheme(
    primary = BrandBlueDark,
    onPrimary = androidx.compose.ui.graphics.Color(0xFF1A2260),
    primaryContainer = androidx.compose.ui.graphics.Color(0xFF2A3380),
    onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFFE4E7FF),
    secondary = BrandTealDark,
    onSecondary = androidx.compose.ui.graphics.Color(0xFF00332F),
    secondaryContainer = androidx.compose.ui.graphics.Color(0xFF00504A),
    onSecondaryContainer = androidx.compose.ui.graphics.Color(0xFFD9F5F1),
    tertiary = BrandOrangeDark,
    onTertiary = androidx.compose.ui.graphics.Color(0xFF3D1B00),
    tertiaryContainer = androidx.compose.ui.graphics.Color(0xFF5C2A00),
    onTertiaryContainer = androidx.compose.ui.graphics.Color(0xFFFFE6D5),
    background = BackgroundDark,
    onBackground = OnSurfaceDark,
    surface = SurfaceDark,
    onSurface = OnSurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = OutlineDark,
    error = ErrorRedDark
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun RealtimeTranscriptionAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // 自定义品牌色优先，不跟随系统取色，保证视觉一致
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
