package kr.kopatcher.app.ui

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class ThemePreference(val key: String, val label: String) {
    SYSTEM("system", "시스템 설정"),
    LIGHT("light", "라이트 · 맑은 하늘"),
    DARK("dark", "다크 · 오로라"),
    ;

    companion object {
        fun fromKey(key: String?): ThemePreference =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

enum class HeaderMode(val key: String, val label: String) {
    COLLAPSING("collapsing", "스크롤 연동"),
    COMPACT("compact", "항상 간결하게"),
    ;

    companion object {
        fun fromKey(key: String?): HeaderMode =
            entries.firstOrNull { it.key == key } ?: COLLAPSING
    }
}

object UiPrefs {
    private const val FILE = "ui_prefs"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_HEADER = "header_mode"

    fun loadTheme(context: Context): ThemePreference =
        ThemePreference.fromKey(context.getSharedPreferences(FILE, 0).getString(KEY_THEME, null))

    fun saveTheme(context: Context, pref: ThemePreference) {
        context.getSharedPreferences(FILE, 0).edit().putString(KEY_THEME, pref.key).apply()
    }

    fun loadHeaderMode(context: Context): HeaderMode =
        HeaderMode.fromKey(context.getSharedPreferences(FILE, 0).getString(KEY_HEADER, null))

    fun saveHeaderMode(context: Context, mode: HeaderMode) {
        context.getSharedPreferences(FILE, 0).edit().putString(KEY_HEADER, mode.key).apply()
    }
}

@Immutable
data class KoPatcherColors(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val outline: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val primary: Color,
    val onPrimary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val success: Color,
    val successContainer: Color,
    val accentBadge: Color,
    val accentBadgeContainer: Color,
    val error: Color,
    val errorContainer: Color,
    val moonGold: Color,
    val speechBg: Color,
    val speechBorder: Color,
    val companionBorder: Color,
    val chipBg: Color,
)

val LightKoColors = KoPatcherColors(
    isDark = false,
    background = Color(0xFFF5F7FC),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFEEF2FC),
    outline = Color(0xFFE2E8F4),
    onSurface = Color(0xFF151D35),
    onSurfaceVariant = Color(0xFF53617C),
    primary = Color(0xFF3457D5),
    onPrimary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEBF0FF),
    onSecondaryContainer = Color(0xFF2B46A8),
    success = Color(0xFF0C7152),
    successContainer = Color(0xFFE6F7F0),
    accentBadge = Color(0xFF2458C8),
    accentBadgeContainer = Color(0xFFE8F1FF),
    error = Color(0xFFB83B28),
    errorContainer = Color(0xFFFDECE9),
    moonGold = Color(0xFFE6A82E),
    speechBg = Color(0xF5FFFFFF),
    speechBorder = Color(0xFFD5E1F8),
    companionBorder = Color(0xFFDCE4F7),
    chipBg = Color(0xFFF0F3FA),
)

val DarkKoColors = KoPatcherColors(
    isDark = true,
    background = Color(0xFF0C1222),
    surface = Color(0xFF151E33),
    surfaceVariant = Color(0xFF16223C),
    outline = Color(0xFF263352),
    onSurface = Color(0xFFF1F5FF),
    onSurfaceVariant = Color(0xFFA4B2CD),
    primary = Color(0xFF49B6FF),
    onPrimary = Color(0xFF0A1426),
    secondaryContainer = Color(0xFF222F4D),
    onSecondaryContainer = Color(0xFFDCE6FF),
    success = Color(0xFF34D399),
    successContainer = Color(0xFF12332C),
    accentBadge = Color(0xFF60C5FF),
    accentBadgeContainer = Color(0xFF132C45),
    error = Color(0xFFF87171),
    errorContainer = Color(0xFF3A1920),
    moonGold = Color(0xFFF6C65B),
    speechBg = Color(0xEB131D36),
    speechBorder = Color(0xFF2D446E),
    companionBorder = Color(0xFF2B3C63),
    chipBg = Color(0xFF1D2944),
)

val LocalKoColors = staticCompositionLocalOf { LightKoColors }

@Composable
fun resolveDarkTheme(pref: ThemePreference): Boolean = when (pref) {
    ThemePreference.SYSTEM -> isSystemInDarkTheme()
    ThemePreference.LIGHT -> false
    ThemePreference.DARK -> true
}

@Composable
fun KoPatcherTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    val ko = if (darkTheme) DarkKoColors else LightKoColors
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = ko.primary,
            onPrimary = ko.onPrimary,
            secondaryContainer = ko.secondaryContainer,
            onSecondaryContainer = ko.onSecondaryContainer,
            background = ko.background,
            onBackground = ko.onSurface,
            surface = ko.surface,
            onSurface = ko.onSurface,
            surfaceVariant = ko.surfaceVariant,
            onSurfaceVariant = ko.onSurfaceVariant,
            outline = ko.outline,
            error = ko.error,
            errorContainer = ko.errorContainer,
        )
    } else {
        lightColorScheme(
            primary = ko.primary,
            onPrimary = ko.onPrimary,
            secondaryContainer = ko.secondaryContainer,
            onSecondaryContainer = ko.onSecondaryContainer,
            background = ko.background,
            onBackground = ko.onSurface,
            surface = ko.surface,
            onSurface = ko.onSurface,
            surfaceVariant = ko.surfaceVariant,
            onSurfaceVariant = ko.onSurfaceVariant,
            outline = ko.outline,
            error = ko.error,
            errorContainer = ko.errorContainer,
        )
    }
    CompositionLocalProvider(LocalKoColors provides ko) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
