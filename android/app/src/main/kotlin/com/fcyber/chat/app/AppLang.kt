package com.fcyber.chat.app

import android.content.Context

/**
 * The account's language for code that runs without a screen (notifications, the call screen, toasts).
 * Audit 2026-12-29: these were Spanish only, even for people who chose English. Only "es" or "en" is kept
 * (not personal data); the screen updates it whenever the language is loaded or changed.
 */
object AppLang {
    private const val PREFS = "ui_lang"
    private const val KEY = "lang"
    @Volatile private var cached: String? = null

    fun set(ctx: Context, lang: String) {
        if (lang != "es" && lang != "en") return
        if (cached == lang) return
        cached = lang
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, lang).apply()
    }

    fun es(ctx: Context): Boolean {
        val l = cached ?: ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.also { cached = it }
        return (l ?: java.util.Locale.getDefault().language) == "es"
    }

    /** The last language saved, or null on a fresh install. */
    fun stored(ctx: Context): String? =
        cached ?: ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.also { cached = it }

    fun t(ctx: Context, es: String, en: String): String = if (es(ctx)) es else en
}
