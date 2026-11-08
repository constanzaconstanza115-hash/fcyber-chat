package com.fcyber.chat.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fcyber.chat.feature.onboarding.OnboardingKey
import com.fcyber.chat.feature.onboarding.OnboardingStrings
import com.fcyber.chat.feature.settings.SettingsScreen

/**
 * Single activity (PRODUCTION_PLAN.md B.1). FLAG_SECURE is set here, before any screen content, so
 * it covers every screen this app ever shows -- blocks screenshots and casting/non-secure display
 * mirroring (PRODUCTION_PLAN.md C7, B.8).
 *
 * Theme/language/TTL state here is in-memory only (`remember`, not `ProfileStore`) until the real
 * identity + storage wiring lands (PRODUCTION_PLAN.md A10 -- deliberately not started without the
 * owner's go-ahead, see docs/PINS.md). This is enough to see and try the real appearance (A9's
 * design pass, 2026-11-08: dark/light + 5 accent colors, requested after the owner said some
 * people dislike a black background) running in the actual app, not just in a mockup.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            var lang by remember { mutableStateOf("es") }
            var themeModeStr by remember { mutableStateOf("auto") }
            var accentStr by remember { mutableStateOf("teal") }
            var ttlSeconds by remember { mutableStateOf(30) }
            var showSettings by remember { mutableStateOf(false) }

            FCyberChatTheme(themeModeFromString(themeModeStr), AccentColor.fromId(accentStr)) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Surface(color = MaterialTheme.colorScheme.error, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                OnboardingStrings.t(lang, OnboardingKey.TEST_BUILD_BANNER),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                color = MaterialTheme.colorScheme.onError,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("FCyber Chat", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = { showSettings = !showSettings }) {
                                Text(if (showSettings) "Atrás" else "Ajustes")
                            }
                        }

                        if (showSettings) {
                            SettingsScreen(
                                lang = lang,
                                onLangChange = { lang = it },
                                ttlSeconds = ttlSeconds,
                                onTtlChange = { ttlSeconds = it },
                                themeMode = themeModeStr,
                                onThemeModeChange = { themeModeStr = it },
                                accent = accentStr,
                                onAccentChange = { accentStr = it },
                            )
                        } else {
                            Text(
                                "FCyber Chat -- skeleton, not built yet (task A9)",
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
