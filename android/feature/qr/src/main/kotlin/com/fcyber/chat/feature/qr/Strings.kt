package com.fcyber.chat.feature.qr

enum class QrKey {
    MY_QR_TITLE, MY_QR_HINT, SCAN_QR_TITLE, SCAN_HINT,
    PASTE_LABEL, PASTE_BUTTON, SCAN_ERROR_INVALID,
    CAMERA_PERMISSION_NEEDED, GRANT_CAMERA_BUTTON,
}

object QrStrings {
    val en: Map<QrKey, String> = mapOf(
        QrKey.MY_QR_TITLE to "My QR",
        QrKey.MY_QR_HINT to "Have the other person scan this to connect",
        QrKey.SCAN_QR_TITLE to "Scan a QR",
        QrKey.SCAN_HINT to "Point the camera at the other person's QR",
        QrKey.PASTE_LABEL to "Or paste the code instead",
        QrKey.PASTE_BUTTON to "Use this code",
        QrKey.SCAN_ERROR_INVALID to "That is not a valid code",
        QrKey.CAMERA_PERMISSION_NEEDED to "Camera permission is needed to scan a QR",
        QrKey.GRANT_CAMERA_BUTTON to "Allow camera",
    )

    val es: Map<QrKey, String> = mapOf(
        QrKey.MY_QR_TITLE to "Mi QR",
        QrKey.MY_QR_HINT to "Que la otra persona escanee esto para conectarse",
        QrKey.SCAN_QR_TITLE to "Escanear un QR",
        QrKey.SCAN_HINT to "Apunta la cámara al QR de la otra persona",
        QrKey.PASTE_LABEL to "O pega el código en su lugar",
        QrKey.PASTE_BUTTON to "Usar este código",
        QrKey.SCAN_ERROR_INVALID to "Ese código no es válido",
        QrKey.CAMERA_PERMISSION_NEEDED to "Se necesita permiso de cámara para escanear un QR",
        QrKey.GRANT_CAMERA_BUTTON to "Permitir cámara",
    )

    fun t(lang: String, key: QrKey): String = (if (lang == "es") es else en)[key]!!
}
