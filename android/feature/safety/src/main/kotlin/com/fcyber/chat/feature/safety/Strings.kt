package com.fcyber.chat.feature.safety

enum class SafetyKey { TITLE, HINT, CLASSICAL_LABEL, HYBRID_LABEL }

object SafetyStrings {
    val en: Map<SafetyKey, String> = mapOf(
        SafetyKey.TITLE to "Safety number",
        SafetyKey.HINT to "Compare these numbers with the other person, in person or over another channel, to confirm nobody is intercepting your connection.",
        SafetyKey.CLASSICAL_LABEL to "Classical",
        SafetyKey.HYBRID_LABEL to "Post-quantum",
    )

    val es: Map<SafetyKey, String> = mapOf(
        SafetyKey.TITLE to "Número de seguridad",
        SafetyKey.HINT to "Compara estos números con la otra persona, en persona o por otro medio, para confirmar que nadie está interceptando tu conexión.",
        SafetyKey.CLASSICAL_LABEL to "Clásico",
        SafetyKey.HYBRID_LABEL to "Poscuántico",
    )

    fun t(lang: String, key: SafetyKey): String = (if (lang == "es") es else en)[key]!!
}
