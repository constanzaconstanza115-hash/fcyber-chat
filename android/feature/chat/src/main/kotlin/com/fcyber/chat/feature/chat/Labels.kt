package com.fcyber.chat.feature.chat

import com.fcyber.chat.feature.messaging.Preview
import com.fcyber.chat.feature.messaging.ViewItem
import com.fcyber.chat.feature.messaging.ViewStatus

/**
 * Pure label functions, deliberately kept out of the Composables (PRODUCTION_PLAN.md A9 test:
 * "previews never contain message text"). [previewLabel] takes only the [Preview] enum, never a
 * message's bytes, so it is structurally impossible for it to leak content -- not just tested to
 * not do so. Same for [placeholderLabel]: it only ever sees a [ViewItem] that is already a
 * placeholder ([ViewItem.Gone]/[ViewItem.Expired]/[ViewItem.PeerWiped]), never [ViewItem.Msg].
 */
fun previewLabel(preview: Preview, lang: String): String = when (preview) {
    Preview.NONE -> ChatStrings.t(lang, ChatKey.PREVIEW_NONE)
    Preview.NEW -> ChatStrings.t(lang, ChatKey.PREVIEW_NEW)
    Preview.OPENED -> ChatStrings.t(lang, ChatKey.PREVIEW_OPENED)
    Preview.EXPIRED -> ChatStrings.t(lang, ChatKey.PREVIEW_EXPIRED)
    Preview.WIPED -> ChatStrings.t(lang, ChatKey.PREVIEW_WIPED)
}

/** Null for [ViewItem.Msg] -- callers render that case separately, revealing text only once opened. */
fun placeholderLabel(item: ViewItem, lang: String): String? = when (item) {
    is ViewItem.Gone -> if (item.count == 1) ChatStrings.t(lang, ChatKey.GONE_ONE) else ChatStrings.t(lang, ChatKey.GONE_MANY).format(item.count)
    is ViewItem.Expired -> if (item.count == 1) ChatStrings.t(lang, ChatKey.EXPIRED_ONE) else ChatStrings.t(lang, ChatKey.EXPIRED_MANY).format(item.count)
    is ViewItem.PeerWiped -> ChatStrings.t(lang, ChatKey.PEER_WIPED)
    is ViewItem.Msg -> null
}

/** For an unopened incoming message only -- the fixed "tap to open" label, never the message's own bytes. */
fun tapToOpenLabel(lang: String): String = ChatStrings.t(lang, ChatKey.TAP_TO_OPEN)

/** True only for an incoming message the user has not opened yet (the one case with no text to show). */
fun isUnopenedIncoming(item: ViewItem.Msg): Boolean = item.status == ViewStatus.NEW

/** For an unopened incoming PHOTO -- distinct from [tapToOpenLabel] so it's clear it's view-once. */
fun tapToOpenImageLabel(lang: String): String = ChatStrings.t(lang, ChatKey.TAP_TO_OPEN_IMAGE)

/**
 * For an already-opened/sent photo -- NEVER the decoded image again, same "no leaking content
 * through a label" rule [placeholderLabel] documents. The caller (`ConversationScreen`) is the
 * only place allowed to decode an image's bytes, and only once, at the exact tap that opens it.
 */
fun imageOpenedLabel(status: ViewStatus, lang: String): String =
    ChatStrings.t(lang, if (status == ViewStatus.SENT) ChatKey.IMAGE_SENT else ChatKey.IMAGE_VIEWED)

/** For an unopened incoming VOICE NOTE -- distinct from [tapToOpenLabel], same reasoning as [tapToOpenImageLabel]. */
fun tapToOpenVoiceLabel(lang: String): String = ChatStrings.t(lang, ChatKey.TAP_TO_OPEN_VOICE)

/** For an already-opened/sent voice note -- NEVER the decoded audio again, same rule as [imageOpenedLabel]. */
fun voiceOpenedLabel(status: ViewStatus, lang: String): String =
    ChatStrings.t(lang, if (status == ViewStatus.SENT) ChatKey.VOICE_SENT else ChatKey.VOICE_HEARD)

/** What one conversation row is, decided in exactly one place -- see [rowKind]. */
enum class RowKind { PLACEHOLDER, IMAGE_UNOPENED, IMAGE_DONE, VOICE_UNOPENED, VOICE_DONE, TEXT_UNOPENED, TEXT }

/**
 * Real bug found 2026-11-10 (reported: a received voice note "no se escucha"): this decision used
 * to live inline in `ConversationScreen`'s `when`, where the generic "unopened incoming message"
 * branch came BEFORE the voice-note branch -- so an unopened voice note matched the generic one
 * first, showed the plain "Mensaje nuevo - toca para abrir" label, and tapping it opened it AS A
 * TEXT MESSAGE (`Disappear.open()` consumed the one allowed open) without ever playing it; the
 * row then just said "Nota de voz escuchada". The voice-specific branch was unreachable. Kind
 * checks (photo/voice) now always come before the generic text fallback, and this is a pure
 * function so LabelsTest can pin that ordering.
 */
fun rowKind(item: ViewItem, isImage: Boolean, isVoice: Boolean): RowKind = when {
    item !is ViewItem.Msg -> RowKind.PLACEHOLDER
    isImage -> if (isUnopenedIncoming(item)) RowKind.IMAGE_UNOPENED else RowKind.IMAGE_DONE
    isVoice -> if (isUnopenedIncoming(item)) RowKind.VOICE_UNOPENED else RowKind.VOICE_DONE
    isUnopenedIncoming(item) -> RowKind.TEXT_UNOPENED
    else -> RowKind.TEXT
}
