package com.fcyber.chat.app

import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * Privacy audit 2026-12-16: asks the keyboard for "incognito" on EVERY text field of the app
 * (IME_FLAG_NO_PERSONALIZED_LEARNING), so Gboard / Samsung Keyboard do not learn, store or sync
 * what is typed here. A keyboard can ignore the flag; the major ones honour it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun NoKeyboardLearning(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
            val incognito = PlatformTextInputMethodRequest { outAttributes ->
                val ic = request.createInputConnection(outAttributes)
                outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                ic
            }
            nextHandler.startInputMethod(incognito)
        },
    ) { content() }
}
