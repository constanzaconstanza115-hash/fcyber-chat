package com.fcyber.chat.feature.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.fcyber.chat.core.wire.Primitives

/**
 * Onboarding (PRODUCTION_PLAN.md A9): language + alias + the liability-consent acceptance
 * (docs memory chat-legal-bis-y-consentimiento). Pure state-in/callbacks-out -- this module owns
 * no storage; `:app` persists the result via `ProfileStore`/`ConsentStore` in `:core:store`.
 *
 * [consentVersion]/[consentText] are the EXACT text being hashed by `ConsentStore` -- callers
 * must pass the string actually shown on screen (here, the localized consent body) so the stored
 * hash matches what the user saw.
 */
@Composable
fun OnboardingScreen(
    lang: String,
    onLangChange: (String) -> Unit,
    alias: String,
    onAliasChange: (String) -> Unit,
    consentAccepted: Boolean,
    onConsentAcceptedChange: (Boolean) -> Unit,
    onContinue: (alias: String, lang: String, consentVersion: String, consentText: String) -> Unit,
    termsText: String,
    privacyText: String,
    testBuild: Boolean = true,
    /** Owner 2026-12-28: "Transferir desde mi teléfono anterior" (same consent first). Null = not offered. */
    onTransferIn: ((lang: String, consentVersion: String, consentText: String) -> Unit)? = null,
) {
    fun t(key: OnboardingKey) = OnboardingStrings.t(lang, key)
    val cleanAlias = Primitives.normalizeAlias(alias)
    val aliasValid = Primitives.isValidAlias(cleanAlias)
    // What gets hashed into the consent record: the summary AND the full texts actually accepted.
    val consentText = consentRecordText(lang, termsText, privacyText)
    var reading by remember { mutableStateOf<Pair<String, String>?>(null) }
    reading?.let { (title, body) -> LegalTextDialog(lang, title, body) { reading = null } }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (testBuild) Text(t(OnboardingKey.TEST_BUILD_BANNER))
        Text(t(OnboardingKey.WELCOME_TITLE))

        Text(t(OnboardingKey.LANG_LABEL))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = lang == "en", onClick = { onLangChange("en") }, label = { Text(t(OnboardingKey.LANG_EN)) })
            FilterChip(selected = lang == "es", onClick = { onLangChange("es") }, label = { Text(t(OnboardingKey.LANG_ES)) })
        }

        OutlinedTextField(
            value = alias,
            onValueChange = onAliasChange,
            label = { Text(t(OnboardingKey.ALIAS_LABEL)) },
            supportingText = { Text(if (alias.isEmpty() || aliasValid) t(OnboardingKey.ALIAS_HINT) else t(OnboardingKey.ALIAS_ERROR)) },
            isError = alias.isNotEmpty() && !aliasValid,
            modifier = Modifier.fillMaxWidth(),
        )

        Text(t(OnboardingKey.CONSENT_TITLE))
        Text(t(OnboardingKey.CONSENT_BODY))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { reading = t(OnboardingKey.READ_TERMS) to termsText }) { Text(t(OnboardingKey.READ_TERMS)) }
            OutlinedButton(onClick = { reading = t(OnboardingKey.READ_PRIVACY) to privacyText }) { Text(t(OnboardingKey.READ_PRIVACY)) }
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(checked = consentAccepted, onCheckedChange = onConsentAcceptedChange)
            Text(t(OnboardingKey.CONSENT_ACCEPT))
        }

        Button(
            enabled = aliasValid && consentAccepted,
            onClick = { onContinue(cleanAlias, lang, CONSENT_VERSION, consentText) },
        ) {
            Text(t(OnboardingKey.CONTINUE_BUTTON))
        }
        if (onTransferIn != null) {
            // Owner 2026-12-28: bring an existing account over from the previous phone (no alias needed:
            // it comes with the account). The terms must still be accepted on this phone first.
            androidx.compose.material3.HorizontalDivider()
            Text(if (lang == "es") "¿Ya usabas FCyber Chat en otro teléfono?" else "Already using FCyber Chat on another phone?")
            OutlinedButton(
                enabled = consentAccepted,
                onClick = { onTransferIn(lang, CONSENT_VERSION, consentText) },
            ) {
                Text(if (lang == "es") "Transferir desde mi teléfono anterior" else "Transfer from my previous phone")
            }
        }
    }
}

/**
 * Bump when CONSENT_BODY or the Terms/Privacy texts change, in either language: `:app` compares the
 * stored version with this one and shows [ReconsentDialog] to anyone who accepted an older one.
 * v4 (2026-12-27): first full Terms of use + Privacy policy, checked against the code and servers.
 * v5 (2026-12-29): Privacy policy point 2 explains "Transfer to new phone" (owner approved).
 */
const val CONSENT_VERSION = "v5"

/** The exact text a consent record stands for: summary + full Terms + full Privacy policy. */
fun consentRecordText(lang: String, termsText: String, privacyText: String): String =
    OnboardingStrings.t(lang, OnboardingKey.CONSENT_BODY) + "\n\n" + termsText + "\n\n" + privacyText

/** A long legal text in a scrollable dialog. */
@Composable
fun LegalTextDialog(lang: String, title: String, body: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) { Text(body) } },
        confirmButton = { TextButton(onClick = onClose) { Text(OnboardingStrings.t(lang, OnboardingKey.CLOSE)) } },
    )
}

/**
 * Shown over the app to someone who accepted an OLDER version of the terms (see [CONSENT_VERSION]).
 * It cannot be dismissed: accept (recorded by `:app`) or exit the app.
 */
@Composable
fun ReconsentDialog(
    lang: String,
    termsText: String,
    privacyText: String,
    onAccept: (consentVersion: String, consentText: String) -> Unit,
    onExit: () -> Unit,
) {
    fun t(key: OnboardingKey) = OnboardingStrings.t(lang, key)
    var reading by remember { mutableStateOf<Pair<String, String>?>(null) }
    val current = reading
    if (current != null) {
        LegalTextDialog(lang, current.first, current.second) { reading = null }
        return
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(t(OnboardingKey.RECONSENT_TITLE)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t(OnboardingKey.CONSENT_BODY))
                TextButton(onClick = { reading = t(OnboardingKey.READ_TERMS) to termsText }) { Text(t(OnboardingKey.READ_TERMS)) }
                TextButton(onClick = { reading = t(OnboardingKey.READ_PRIVACY) to privacyText }) { Text(t(OnboardingKey.READ_PRIVACY)) }
            }
        },
        confirmButton = {
            Button(onClick = { onAccept(CONSENT_VERSION, consentRecordText(lang, termsText, privacyText)) }) {
                Text(t(OnboardingKey.RECONSENT_ACCEPT))
            }
        },
        dismissButton = { TextButton(onClick = onExit) { Text(t(OnboardingKey.RECONSENT_EXIT)) } },
    )
}
