package com.fcyber.chat.app

/**
 * Audit 2026-12-26 (3rd round): what a RECEIVED document may be opened as. The sender controls
 * both the file name and the MIME type it declares, so neither is trusted: the type is derived
 * here from the (already cleaned) name's extension, from a fixed list, and Android app packages
 * are refused outright -- this app holds REQUEST_INSTALL_PACKAGES for its own updates, so opening
 * a received APK would hand a contact a two-tap path to install anything.
 */

private val INSTALLER_EXTENSIONS = setOf("apk", "apks", "apkm", "xapk", "aab", "dex")

private val MIME_BY_EXTENSION = mapOf(
    "pdf" to "application/pdf",
    "txt" to "text/plain",
    "csv" to "text/csv",
    "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif", "webp" to "image/webp",
    "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "ogg" to "audio/ogg", "wav" to "audio/wav",
    "mp4" to "video/mp4", "3gp" to "video/3gpp", "webm" to "video/webm",
    "doc" to "application/msword",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xls" to "application/vnd.ms-excel",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "ppt" to "application/vnd.ms-powerpoint",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "odt" to "application/vnd.oasis.opendocument.text",
    "zip" to "application/zip",
)

/** The MIME type to open [safeName] with, or null if it must not be opened (an app installer). */
internal fun openableMime(safeName: String): String? {
    val ext = safeName.substringAfterLast('.', "").lowercase().trim()
    if (ext in INSTALLER_EXTENSIONS) return null
    return MIME_BY_EXTENSION[ext] ?: "application/octet-stream"
}

/** True if [bytes] look like an Android package whatever the name says (a ZIP holding AndroidManifest.xml or classes.dex). */
internal fun looksLikeAndroidPackage(bytes: ByteArray): Boolean {
    if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) return false
    val markers = listOf("AndroidManifest.xml", "classes.dex").map { it.toByteArray(Charsets.US_ASCII) }
    return markers.any { indexOf(bytes, it) >= 0 }
}

private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
    if (needle.isEmpty() || hay.size < needle.size) return -1
    outer@ for (i in 0..hay.size - needle.size) {
        for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
        return i
    }
    return -1
}
