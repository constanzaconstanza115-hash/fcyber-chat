package com.fcyber.chat.feature.onboarding

/**
 * Hand-rolled i18n (PRODUCTION_PLAN.md A9: "ES/EN with accents"), not Android resources, so key
 * parity between languages is a plain JVM test (`en.keys == es.keys`), not an instrumented one.
 */
enum class OnboardingKey {
    WELCOME_TITLE, LANG_LABEL, LANG_EN, LANG_ES,
    ALIAS_LABEL, ALIAS_HINT, ALIAS_ERROR,
    CONSENT_TITLE, CONSENT_BODY, CONSENT_ACCEPT,
    CONTINUE_BUTTON, TEST_BUILD_BANNER,
    // v4 (2026-12-27): the full Terms + Privacy texts (owned by :feature:settings, passed in by :app)
    // can be opened from here, and users who accepted an older version are asked again.
    READ_TERMS, READ_PRIVACY, CLOSE, RECONSENT_TITLE, RECONSENT_ACCEPT, RECONSENT_EXIT,
}

object OnboardingStrings {
    val en: Map<OnboardingKey, String> = mapOf(
        OnboardingKey.WELCOME_TITLE to "Welcome",
        OnboardingKey.LANG_LABEL to "Language",
        OnboardingKey.LANG_EN to "English",
        OnboardingKey.LANG_ES to "Español",
        OnboardingKey.ALIAS_LABEL to "Your alias",
        OnboardingKey.ALIAS_HINT to "1-32 characters, shown to people you connect with",
        OnboardingKey.ALIAS_ERROR to "Use 1 to 32 characters (letters, numbers or emoji)",
        OnboardingKey.CONSENT_TITLE to "Before you continue",
        OnboardingKey.CONSENT_BODY to
            "In short: messages and calls are end-to-end encrypted and we cannot see them. " +
                "Messages travel through Tor; calls go through our server in Finland, which sees " +
                "your IP address while the call lasts. We do not ask for your phone number, email " +
                "or name, and we do not sell anything about you. You alone are responsible for how " +
                "you use the app, it is provided \"as is\", and you must be 18 or older.\n\n" +
                "Please read the full Terms of use and Privacy policy before accepting.",
        OnboardingKey.CONSENT_ACCEPT to "I am 18 or older, and I have read and accept the Terms of use and the Privacy policy",
        OnboardingKey.CONTINUE_BUTTON to "Continue",
        OnboardingKey.TEST_BUILD_BANNER to "No independent security audit yet. You alone are responsible for what you send and receive.",
        OnboardingKey.READ_TERMS to "Terms of use",
        OnboardingKey.READ_PRIVACY to "Privacy policy",
        OnboardingKey.CLOSE to "Close",
        OnboardingKey.RECONSENT_TITLE to "We updated the Terms and the Privacy policy",
        OnboardingKey.RECONSENT_ACCEPT to "I am 18 or older and I accept",
        OnboardingKey.RECONSENT_EXIT to "Exit",
    )

    val es: Map<OnboardingKey, String> = mapOf(
        OnboardingKey.WELCOME_TITLE to "Bienvenido",
        OnboardingKey.LANG_LABEL to "Idioma",
        OnboardingKey.LANG_EN to "English",
        OnboardingKey.LANG_ES to "Español",
        OnboardingKey.ALIAS_LABEL to "Tu alias",
        OnboardingKey.ALIAS_HINT to "1-32 caracteres, lo ve la gente con quien te conectas",
        OnboardingKey.ALIAS_ERROR to "Escribí entre 1 y 32 caracteres (letras, números o emojis)",
        OnboardingKey.CONSENT_TITLE to "Antes de continuar",
        OnboardingKey.CONSENT_BODY to
            "En resumen: los mensajes y las llamadas van cifrados de extremo a extremo y no " +
                "podemos verlos. Los mensajes viajan por Tor; las llamadas pasan por nuestro " +
                "servidor en Finlandia, que ve tu dirección IP mientras dura la llamada. No te " +
                "pedimos teléfono, correo ni nombre, y no vendemos nada sobre ti. Solo tú eres " +
                "responsable de cómo usas la app, se ofrece \"tal como está\" y debes tener 18 años " +
                "o más.\n\n" +
                "Lee los Términos de uso y la Política de privacidad completos antes de aceptar.",
        OnboardingKey.CONSENT_ACCEPT to "Tengo 18 años o más, y leí y acepto los Términos de uso y la Política de privacidad",
        OnboardingKey.CONTINUE_BUTTON to "Continuar",
        OnboardingKey.TEST_BUILD_BANNER to "Todavía sin auditoría de seguridad independiente. Tú, y solo tú, eres responsable de lo que envíes y recibas.",
        OnboardingKey.READ_TERMS to "Términos de uso",
        OnboardingKey.READ_PRIVACY to "Política de privacidad",
        OnboardingKey.CLOSE to "Cerrar",
        OnboardingKey.RECONSENT_TITLE to "Actualizamos los Términos y la Política de privacidad",
        OnboardingKey.RECONSENT_ACCEPT to "Tengo 18 años o más y acepto",
        OnboardingKey.RECONSENT_EXIT to "Salir",
    )

    fun t(lang: String, key: OnboardingKey): String = (if (lang == "es") es else en)[key]!!
}
