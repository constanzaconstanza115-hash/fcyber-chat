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
}

object OnboardingStrings {
    val en: Map<OnboardingKey, String> = mapOf(
        OnboardingKey.WELCOME_TITLE to "Welcome",
        OnboardingKey.LANG_LABEL to "Language",
        OnboardingKey.LANG_EN to "English",
        OnboardingKey.LANG_ES to "Español",
        OnboardingKey.ALIAS_LABEL to "Your alias",
        OnboardingKey.ALIAS_HINT to "1-32 characters, shown to people you connect with",
        OnboardingKey.ALIAS_ERROR to "Enter a valid alias",
        OnboardingKey.CONSENT_TITLE to "Before you continue",
        OnboardingKey.CONSENT_BODY to
            "This app deletes messages shortly after they are read and keeps no record of what " +
                "was said. You are responsible for what you send and receive. FCyberSecurity LLC " +
                "cannot recover deleted messages or see their content.",
        OnboardingKey.CONSENT_ACCEPT to "I have read and accept this",
        OnboardingKey.CONTINUE_BUTTON to "Continue",
        OnboardingKey.TEST_BUILD_BANNER to "TEST BUILD - NOT FOR REAL SECRETS",
    )

    val es: Map<OnboardingKey, String> = mapOf(
        OnboardingKey.WELCOME_TITLE to "Bienvenido",
        OnboardingKey.LANG_LABEL to "Idioma",
        OnboardingKey.LANG_EN to "English",
        OnboardingKey.LANG_ES to "Español",
        OnboardingKey.ALIAS_LABEL to "Tu alias",
        OnboardingKey.ALIAS_HINT to "1-32 caracteres, lo ve la gente con quien te conectas",
        OnboardingKey.ALIAS_ERROR to "Ingresa un alias válido",
        OnboardingKey.CONSENT_TITLE to "Antes de continuar",
        OnboardingKey.CONSENT_BODY to
            "Esta aplicación borra los mensajes poco después de leerlos y no guarda registro de " +
                "lo que se dijo. Tú eres responsable de lo que envías y recibes. FCyberSecurity " +
                "LLC no puede recuperar mensajes borrados ni ver su contenido.",
        OnboardingKey.CONSENT_ACCEPT to "Leí y acepto esto",
        OnboardingKey.CONTINUE_BUTTON to "Continuar",
        OnboardingKey.TEST_BUILD_BANNER to "VERSIÓN DE PRUEBA - NO USAR PARA SECRETOS REALES",
    )

    fun t(lang: String, key: OnboardingKey): String = (if (lang == "es") es else en)[key]!!
}
