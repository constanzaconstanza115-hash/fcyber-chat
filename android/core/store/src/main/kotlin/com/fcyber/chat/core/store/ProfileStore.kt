package com.fcyber.chat.core.store

import com.fcyber.chat.core.wire.Primitives.isValidAlias
import net.zetetic.database.sqlcipher.SQLiteDatabase

val VALID_THEME_MODES = setOf("dark", "light", "auto")
val VALID_ACCENTS = setOf("teal", "blue", "purple", "green", "orange", "neon")

/** The owner's own onboarding choices: alias, UI language ("en"/"es"), disappear TTL (20 or 30s), appearance. */
class Profile(val ownAlias: String, val lang: String, val ttlSeconds: Int, val themeMode: String, val accent: String)

class ProfileStore(private val db: SQLiteDatabase) {
    fun save(ownAlias: String, lang: String, ttlSeconds: Int = 30, themeMode: String = "auto", accent: String = "teal") {
        require(lang == "en" || lang == "es") { "bad_lang" }
        require(ttlSeconds == 20 || ttlSeconds == 30) { "bad_ttl" }
        require(themeMode in VALID_THEME_MODES) { "bad_theme_mode" }
        require(accent in VALID_ACCENTS) { "bad_accent" }
        db.execSQL(
            "INSERT OR REPLACE INTO profile (id, own_alias, lang, ttl_seconds, theme_mode, accent) VALUES (1, ?, ?, ?, ?, ?)",
            arrayOf(ownAlias, lang, ttlSeconds, themeMode, accent),
        )
    }

    fun get(): Profile? =
        db.rawQuery("SELECT own_alias, lang, ttl_seconds, theme_mode, accent FROM profile WHERE id = 1", null).use { c ->
            if (!c.moveToFirst()) null else Profile(c.getString(0), c.getString(1), c.getInt(2), c.getString(3), c.getString(4))
        }

    /** Lets the owner change their own display name later -- it's what a new contact sees when they scan this device's QR. */
    fun setAlias(ownAlias: String) {
        require(isValidAlias(ownAlias)) { "bad_alias" }
        db.execSQL("UPDATE profile SET own_alias = ? WHERE id = 1", arrayOf(ownAlias))
    }

    fun setLang(lang: String) {
        require(lang == "en" || lang == "es") { "bad_lang" }
        db.execSQL("UPDATE profile SET lang = ? WHERE id = 1", arrayOf(lang))
    }

    fun setTtl(ttlSeconds: Int) {
        require(ttlSeconds == 20 || ttlSeconds == 30) { "bad_ttl" }
        db.execSQL("UPDATE profile SET ttl_seconds = ? WHERE id = 1", arrayOf(ttlSeconds))
    }

    fun setThemeMode(themeMode: String) {
        require(themeMode in VALID_THEME_MODES) { "bad_theme_mode" }
        db.execSQL("UPDATE profile SET theme_mode = ? WHERE id = 1", arrayOf(themeMode))
    }

    fun setAccent(accent: String) {
        require(accent in VALID_ACCENTS) { "bad_accent" }
        db.execSQL("UPDATE profile SET accent = ? WHERE id = 1", arrayOf(accent))
    }
}
