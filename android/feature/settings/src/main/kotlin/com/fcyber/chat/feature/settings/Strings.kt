package com.fcyber.chat.feature.settings

enum class SettingsKey {
    TITLE, LANG_LABEL, LANG_EN, LANG_ES, TTL_LABEL, TTL_20, TTL_30,
    APPEARANCE_LABEL, THEME_DARK, THEME_LIGHT, THEME_AUTO, ACCENT_LABEL,
}

object SettingsStrings {
    val en: Map<SettingsKey, String> = mapOf(
        SettingsKey.TITLE to "Settings",
        SettingsKey.LANG_LABEL to "Language",
        SettingsKey.LANG_EN to "English",
        SettingsKey.LANG_ES to "Español",
        SettingsKey.TTL_LABEL to "Delete messages after opening, in",
        SettingsKey.TTL_20 to "20 seconds",
        SettingsKey.TTL_30 to "30 seconds",
        SettingsKey.APPEARANCE_LABEL to "Appearance",
        SettingsKey.THEME_DARK to "Dark",
        SettingsKey.THEME_LIGHT to "Light",
        SettingsKey.THEME_AUTO to "Automatic",
        SettingsKey.ACCENT_LABEL to "Accent color",
    )

    val es: Map<SettingsKey, String> = mapOf(
        SettingsKey.TITLE to "Configuración",
        SettingsKey.LANG_LABEL to "Idioma",
        SettingsKey.LANG_EN to "English",
        SettingsKey.LANG_ES to "Español",
        SettingsKey.TTL_LABEL to "Borrar mensajes después de abrirlos, en",
        SettingsKey.TTL_20 to "20 segundos",
        SettingsKey.TTL_30 to "30 segundos",
        SettingsKey.APPEARANCE_LABEL to "Apariencia",
        SettingsKey.THEME_DARK to "Oscuro",
        SettingsKey.THEME_LIGHT to "Claro",
        SettingsKey.THEME_AUTO to "Automático",
        SettingsKey.ACCENT_LABEL to "Color de acento",
    )

    fun t(lang: String, key: SettingsKey): String = (if (lang == "es") es else en)[key]!!
}
