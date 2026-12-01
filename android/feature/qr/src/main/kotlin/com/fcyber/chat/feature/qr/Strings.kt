package com.fcyber.chat.feature.qr

enum class QrKey {
    MY_QR_TITLE, MY_QR_HINT, SCAN_QR_TITLE, SCAN_HINT,
    PASTE_LABEL, PASTE_BUTTON, SCAN_ERROR_INVALID,
    CAMERA_PERMISSION_NEEDED, GRANT_CAMERA_BUTTON,
    MY_QR_LINK_LABEL, COPY_LINK_BUTTON, LINK_COPIED,
    LINK_RULE, CHANGE_LINK_BUTTON, LINK_CHANGED,
}

object QrStrings {
    val en: Map<QrKey, String> = mapOf(
        QrKey.MY_QR_TITLE to "My QR",
        QrKey.MY_QR_HINT to "Nearby: have them scan this. Far away: copy the link below and send it.",
        QrKey.SCAN_QR_TITLE to "Scan a QR",
        QrKey.SCAN_HINT to "Point the camera at the other person's QR",
        QrKey.PASTE_LABEL to "Or paste the code instead",
        QrKey.PASTE_BUTTON to "Use this code",
        QrKey.SCAN_ERROR_INVALID to "That is not a valid code",
        QrKey.CAMERA_PERMISSION_NEEDED to "Camera permission is needed to scan a QR",
        QrKey.GRANT_CAMERA_BUTTON to "Allow camera",
        QrKey.MY_QR_LINK_LABEL to "Your invite link",
        QrKey.COPY_LINK_BUTTON to "Copy link",
        QrKey.LINK_COPIED to "Link copied",
        QrKey.LINK_RULE to "Works for one person and expires in 7 days.",
        QrKey.CHANGE_LINK_BUTTON to "Change my link",
        QrKey.LINK_CHANGED to "Done: your previous link no longer works.",
    )

    val es: Map<QrKey, String> = mapOf(
        QrKey.MY_QR_TITLE to "Mi QR",
        QrKey.MY_QR_HINT to "Cerca: que lo escaneen. Lejos: copia el link de abajo y envíalo.",
        QrKey.SCAN_QR_TITLE to "Escanear un QR",
        QrKey.SCAN_HINT to "Apunta la cámara al QR de la otra persona",
        QrKey.PASTE_LABEL to "O pega el código en su lugar",
        QrKey.PASTE_BUTTON to "Usar este código",
        QrKey.SCAN_ERROR_INVALID to "Ese código no es válido",
        QrKey.CAMERA_PERMISSION_NEEDED to "Se necesita permiso de cámara para escanear un QR",
        QrKey.GRANT_CAMERA_BUTTON to "Permitir cámara",
        QrKey.MY_QR_LINK_LABEL to "Tu link de invitación",
        QrKey.COPY_LINK_BUTTON to "Copiar link",
        QrKey.LINK_COPIED to "Link copiado",
        QrKey.LINK_RULE to "Sirve para una sola persona y vence en 7 días.",
        QrKey.CHANGE_LINK_BUTTON to "Cambiar mi link",
        QrKey.LINK_CHANGED to "Listo: tu link anterior ya no sirve.",
    )

    fun t(lang: String, key: QrKey): String = (if (lang == "es") es else en)[key]!!
}
