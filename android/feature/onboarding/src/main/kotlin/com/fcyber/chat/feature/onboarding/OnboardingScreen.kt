package com.fcyber.chat.feature.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
    testBuild: Boolean = true,
) {
    fun t(key: OnboardingKey) = OnboardingStrings.t(lang, key)
    val cleanAlias = Primitives.normalizeAlias(alias)
    val aliasValid = Primitives.isValidAlias(cleanAlias)
    val consentText = t(OnboardingKey.CONSENT_BODY)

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
        Text(consentText)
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
    }
}

/** Bump when CONSENT_BODY's wording changes for either language -- forces re-acceptance. */
const val CONSENT_VERSION = "v3"
