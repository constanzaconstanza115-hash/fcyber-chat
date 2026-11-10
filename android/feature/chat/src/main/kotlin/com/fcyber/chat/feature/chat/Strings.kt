package com.fcyber.chat.feature.chat

enum class ChatKey {
    FIXED_NOTICE, SEND_BUTTON, MESSAGE_HINT,
    TAP_TO_OPEN, GONE_ONE, GONE_MANY, EXPIRED_ONE, EXPIRED_MANY, PEER_WIPED,
    PREVIEW_NEW, PREVIEW_OPENED, PREVIEW_EXPIRED, PREVIEW_WIPED, PREVIEW_NONE,
    DELETE_CHAT_BUTTON, DELETE_CHAT_CONFIRM_PROMPT, DELETE_CHAT_CONFIRM_YES, DELETE_CHAT_CONFIRM_NO,
    REPLYING_TO, CANCEL_REPLY, RENAME_BUTTON,
    TAP_TO_OPEN_IMAGE, IMAGE_SENT, IMAGE_VIEWED,
}

/** Hand-rolled i18n, same reasoning as `feature.onboarding.OnboardingStrings`. */
object ChatStrings {
    val en: Map<ChatKey, String> = mapOf(
        ChatKey.FIXED_NOTICE to "Messages are deleted shortly after they are read",
        ChatKey.SEND_BUTTON to "Send",
        ChatKey.MESSAGE_HINT to "Message",
        ChatKey.TAP_TO_OPEN to "New message - tap to open",
        ChatKey.GONE_ONE to "1 message opened and gone",
        ChatKey.GONE_MANY to "%d messages opened and gone",
        ChatKey.EXPIRED_ONE to "1 message expired unread (3 h)",
        ChatKey.EXPIRED_MANY to "%d messages expired unread (3 h)",
        ChatKey.PEER_WIPED to "The other person deleted this chat",
        ChatKey.PREVIEW_NEW to "New message - tap to open",
        ChatKey.PREVIEW_OPENED to "Opened",
        ChatKey.PREVIEW_EXPIRED to "Expired unread (3 h)",
        ChatKey.PREVIEW_WIPED to "Chat deleted",
        ChatKey.PREVIEW_NONE to "",
        ChatKey.DELETE_CHAT_BUTTON to "Delete chat",
        ChatKey.DELETE_CHAT_CONFIRM_PROMPT to "Delete this chat for you? This cannot be undone.",
        ChatKey.DELETE_CHAT_CONFIRM_YES to "Delete",
        ChatKey.DELETE_CHAT_CONFIRM_NO to "Cancel",
        ChatKey.REPLYING_TO to "Replying",
        ChatKey.CANCEL_REPLY to "Cancel reply",
        ChatKey.RENAME_BUTTON to "Rename",
        ChatKey.TAP_TO_OPEN_IMAGE to "Photo - tap to view (once only)",
        ChatKey.IMAGE_SENT to "Photo sent",
        ChatKey.IMAGE_VIEWED to "Photo viewed",
    )

    val es: Map<ChatKey, String> = mapOf(
        ChatKey.FIXED_NOTICE to "Los mensajes se borran poco después de leerse",
        ChatKey.SEND_BUTTON to "Enviar",
        ChatKey.MESSAGE_HINT to "Mensaje",
        ChatKey.TAP_TO_OPEN to "Mensaje nuevo - toca para abrir",
        ChatKey.GONE_ONE to "1 mensaje abierto y borrado",
        ChatKey.GONE_MANY to "%d mensajes abiertos y borrados",
        ChatKey.EXPIRED_ONE to "1 mensaje venció sin abrir (3 h)",
        ChatKey.EXPIRED_MANY to "%d mensajes vencieron sin abrir (3 h)",
        ChatKey.PEER_WIPED to "La otra persona borró este chat",
        ChatKey.PREVIEW_NEW to "Mensaje nuevo - toca para abrir",
        ChatKey.PREVIEW_OPENED to "Abierto",
        ChatKey.PREVIEW_EXPIRED to "Venció sin abrir (3 h)",
        ChatKey.PREVIEW_WIPED to "Chat borrado",
        ChatKey.PREVIEW_NONE to "",
        ChatKey.DELETE_CHAT_BUTTON to "Borrar chat",
        ChatKey.DELETE_CHAT_CONFIRM_PROMPT to "¿Borrar este chat para ti? No se puede deshacer.",
        ChatKey.DELETE_CHAT_CONFIRM_YES to "Borrar",
        ChatKey.DELETE_CHAT_CONFIRM_NO to "Cancelar",
        ChatKey.REPLYING_TO to "Respondiendo",
        ChatKey.CANCEL_REPLY to "Cancelar respuesta",
        ChatKey.RENAME_BUTTON to "Renombrar",
        ChatKey.TAP_TO_OPEN_IMAGE to "Foto - toca para verla (una sola vez)",
        ChatKey.IMAGE_SENT to "Foto enviada",
        ChatKey.IMAGE_VIEWED to "Foto vista",
    )

    fun t(lang: String, key: ChatKey): String = (if (lang == "es") es else en)[key]!!
}
