package com.v2fin.app.ui.theme

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import java.util.Locale

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class AppLanguage { SYSTEM, EN, FA }

object V2FinColors {
    val Cyan = Color(0xFF06B6D4)
    val Emerald = Color(0xFF10B981)
    val Purple = Color(0xFF7C3AED)
    val Amber = Color(0xFFF59E0B)
    val Rose = Color(0xFFF43F5E)

    val DarkBg = Color(0xFF0B1020)
    val DarkSurface = Color(0xFF131B2E)
    val DarkSurfaceAlt = Color(0xFF1B2640)
    val DarkText = Color(0xFFEEF3FF)
    val DarkMuted = Color(0xFF9AA9C4)

    val LightBg = Color(0xFFF4F7FC)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceAlt = Color(0xFFEAF0FA)
    val LightText = Color(0xFF0F172A)
    val LightMuted = Color(0xFF475569)
}

private val DarkScheme = darkColorScheme(
    primary = V2FinColors.Cyan,
    onPrimary = Color(0xFF04131B),
    secondary = V2FinColors.Emerald,
    onSecondary = Color(0xFF041913),
    tertiary = V2FinColors.Purple,
    background = V2FinColors.DarkBg,
    onBackground = V2FinColors.DarkText,
    surface = V2FinColors.DarkSurface,
    onSurface = V2FinColors.DarkText,
    surfaceVariant = V2FinColors.DarkSurfaceAlt,
    onSurfaceVariant = V2FinColors.DarkMuted,
    error = V2FinColors.Rose,
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    secondary = Color(0xFF059669),
    onSecondary = Color.White,
    tertiary = V2FinColors.Purple,
    background = V2FinColors.LightBg,
    onBackground = V2FinColors.LightText,
    surface = V2FinColors.LightSurface,
    onSurface = V2FinColors.LightText,
    surfaceVariant = V2FinColors.LightSurfaceAlt,
    onSurfaceVariant = V2FinColors.LightMuted,
    error = Color(0xFFE11D48),
)

fun resolveLocale(language: AppLanguage): Locale {
    return when (language) {
        AppLanguage.FA -> Locale("fa", "IR")
        AppLanguage.EN -> Locale("en", "US")
        AppLanguage.SYSTEM -> Locale.getDefault()
    }
}

fun resolveIsRtl(language: AppLanguage): Boolean {
    return when (language) {
        AppLanguage.FA -> true
        AppLanguage.EN -> false
        AppLanguage.SYSTEM -> {
            val code = Locale.getDefault().language.lowercase(Locale.ROOT)
            code == "fa" || code == "ar" || code == "he" || code == "ur"
        }
    }
}

/**
 * Wraps the base context so Android `stringResource(...)` resolves the chosen locale
 * dynamically while keeping Activity-backed calls working if needed via `baseContext`.
 */
private class LocalizedContextWrapper(
    base: Context,
    private val localized: Context,
) : ContextWrapper(base) {
    override fun getResources() = localized.resources
    override fun getAssets() = localized.assets
}

@Composable
fun V2FinTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    language: AppLanguage = AppLanguage.SYSTEM,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val baseContext = LocalContext.current
    val baseConfig = LocalConfiguration.current
    val targetLocale = remember(language, baseConfig) { resolveLocale(language) }
    val dir = if (resolveIsRtl(language)) LayoutDirection.Rtl else LayoutDirection.Ltr

    val (localizedConfig, localizedContext) = remember(baseContext, baseConfig, targetLocale) {
        val cfg = Configuration(baseConfig).apply {
            setLocale(targetLocale)
            setLayoutDirection(targetLocale)
        }
        val wrapped = LocalizedContextWrapper(baseContext, baseContext.createConfigurationContext(cfg))
        cfg to wrapped
    }

    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides localizedConfig,
        LocalLayoutDirection provides dir,
    ) {
        MaterialTheme(
            colorScheme = if (useDark) DarkScheme else LightScheme,
            content = content,
        )
    }
}
