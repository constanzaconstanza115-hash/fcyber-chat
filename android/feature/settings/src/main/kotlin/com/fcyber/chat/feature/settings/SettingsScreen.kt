package com.fcyber.chat.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.fcyber.chat.core.wire.Primitives

/** Representative swatch colors for the 5 accents `:core:store`'s `VALID_ACCENTS` allows -- `:app` maps the chosen id to its real theme seed. */
private val ACCENT_SWATCHES: List<Pair<String, Color>> = listOf(
    "teal" to Color(0xFF4FD1C5),
    "blue" to Color(0xFF6C8EFF),
    "purple" to Color(0xFFB18CFF),
    "green" to Color(0xFF7ED99A),
    "orange" to Color(0xFFFF9F6B),
    // Owner 2026-12-02: "FCyber" neon cyan on deep navy (its own dark AND light look, see :app Theme.kt).
    "neon" to Color(0xFF00E0F0),
)

/** State-in/callbacks-out, same as every other A9 screen -- `:app` persists via `ProfileStore` and applies the real theme. */
@Composable
fun SettingsScreen(
    lang: String,
    onLangChange: (String) -> Unit,
    alias: String,
    onAliasChange: (String) -> Unit,
    ttlSeconds: Int,
    onTtlChange: (Int) -> Unit,
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    accent: String,
    onAccentChange: (String) -> Unit,
    /** Owner 2026-12-28: opens "Transferir a teléfono nuevo". Null = not offered. */
    onTransferOut: (() -> Unit)? = null,
) {
    fun t(key: SettingsKey) = SettingsStrings.t(lang, key)
    val aliasValid = Primitives.isValidAlias(Primitives.normalizeAlias(alias))
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Profile header -- its own look on purpose (owner 2026-11-30: "que no sea tan parecida a
        // WhatsApp"). A left-aligned card with a round initial + the name, not WhatsApp's big centred
        // photo. The name is still edited in the field below.
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        alias.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "🙂",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Column {
                    Text(
                        alias.ifBlank { t(SettingsKey.ALIAS_LABEL) },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        t(SettingsKey.ALIAS_HINT),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Text(t(SettingsKey.ALIAS_LABEL))
        OutlinedTextField(
            value = alias,
            onValueChange = onAliasChange,
            isError = alias.isNotEmpty() && !aliasValid,
            supportingText = { Text(t(SettingsKey.ALIAS_HINT)) },
            modifier = Modifier.fillMaxWidth(),
        )

        Text(t(SettingsKey.LANG_LABEL))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = lang == "en", onClick = { onLangChange("en") }, label = { Text(t(SettingsKey.LANG_EN)) })
            FilterChip(selected = lang == "es", onClick = { onLangChange("es") }, label = { Text(t(SettingsKey.LANG_ES)) })
        }

        Text(t(SettingsKey.APPEARANCE_LABEL))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = themeMode == "dark", onClick = { onThemeModeChange("dark") }, label = { Text(t(SettingsKey.THEME_DARK)) })
            FilterChip(selected = themeMode == "light", onClick = { onThemeModeChange("light") }, label = { Text(t(SettingsKey.THEME_LIGHT)) })
            FilterChip(selected = themeMode == "auto", onClick = { onThemeModeChange("auto") }, label = { Text(t(SettingsKey.THEME_AUTO)) })
        }

        Text(t(SettingsKey.ACCENT_LABEL))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((id, color) in ACCENT_SWATCHES) {
                val selected = accent == id
                Column(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(width = if (selected) 2.dp else 0.dp, color = Color.White, shape = CircleShape)
                        .clickable { onAccentChange(id) },
                ) {}
            }
        }

        Text(t(SettingsKey.TTL_LABEL))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = ttlSeconds == 20, onClick = { onTtlChange(20) }, label = { Text(t(SettingsKey.TTL_20)) })
            FilterChip(selected = ttlSeconds == 30, onClick = { onTtlChange(30) }, label = { Text(t(SettingsKey.TTL_30)) })
        }

        if (onTransferOut != null) {
            HorizontalDivider()
            Text(if (lang == "es") "Teléfono nuevo" else "New phone")
            Text(
                if (lang == "es") "Pasa tu cuenta, contactos y grupos a otro teléfono. Este dejará de funcionar con la cuenta."
                else "Move your account, contacts and groups to another phone. This one will stop working with the account.",
                style = MaterialTheme.typography.bodySmall,
            )
            androidx.compose.material3.OutlinedButton(onClick = onTransferOut) {
                Text(if (lang == "es") "Transferir a teléfono nuevo" else "Transfer to new phone")
            }
        }

        HorizontalDivider()
        Text(t(SettingsKey.LEGAL_SECTION))
        LegalRow(t(SettingsKey.TERMS_TITLE), t(SettingsKey.TERMS_BODY))
        LegalRow(t(SettingsKey.PRIVACY_TITLE), t(SettingsKey.PRIVACY_BODY))
        LegalRow(t(SettingsKey.HELP_TITLE), t(SettingsKey.HELP_BODY))
        LegalRow(t(SettingsKey.FEEDBACK_TITLE), t(SettingsKey.FEEDBACK_BODY))
        LegalRow(t(SettingsKey.SOURCE_TITLE), t(SettingsKey.SOURCE_BODY))
        val uriHandler = LocalUriHandler.current
        TextButton(onClick = { runCatching { uriHandler.openUri(SOURCE_CODE_URL) } }) {
            Text(t(SettingsKey.SOURCE_OPEN))
        }

        HorizontalDivider()
        LegalRow(t(SettingsKey.SUPPORT_TITLE), t(SettingsKey.SUPPORT_BODY))
        TextButton(onClick = { runCatching { uriHandler.openUri(supportUrl(lang)) } }) {
            Text("\uD83D\uDC99 " + t(SettingsKey.SUPPORT_OPEN))
        }
    }
}

/** A tappable title that expands to show its body text -- keeps the long legal/help copy out of the
 *  way until the user opens it, with no navigation plumbing needed in `:app`. */
@Composable
private fun LegalRow(title: String, body: String) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (expanded) "$title  –" else "$title  +")
        if (expanded) Text(body)
    }
}
