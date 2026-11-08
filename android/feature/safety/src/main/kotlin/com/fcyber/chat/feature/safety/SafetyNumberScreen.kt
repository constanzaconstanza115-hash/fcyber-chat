package com.fcyber.chat.feature.safety

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fcyber.chat.core.crypto.SafetyNumber

/** Passive display only (PRODUCTION_PLAN.md A9/A10: compared visually with the other device). */
@Composable
fun SafetyNumberScreen(numbers: SafetyNumber, lang: String) {
    fun t(key: SafetyKey) = SafetyStrings.t(lang, key)
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(t(SafetyKey.TITLE))
        Text(t(SafetyKey.HINT))
        Text(t(SafetyKey.CLASSICAL_LABEL))
        Text(numbers.classical)
        Text(t(SafetyKey.HYBRID_LABEL))
        Text(numbers.hybrid)
    }
}
