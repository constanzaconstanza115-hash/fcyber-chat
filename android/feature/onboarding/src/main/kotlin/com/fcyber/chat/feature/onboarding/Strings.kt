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
        OnboardingKey.ALIAS_ERROR to "Use 1 to 32 characters (letters, numbers or emoji)",
        OnboardingKey.CONSENT_TITLE to "Before you continue",
        OnboardingKey.CONSENT_BODY to
            "This app deletes messages shortly after they are read and keeps no record of what " +
                "was said. Because of that, FCyberSecurity LLC cannot see, recover, moderate, or " +
                "provide as evidence anything sent or received through this app, under any " +
                "circumstance. YOU alone are fully responsible for everything you send, receive, " +
                "or do using this app, and for who you choose to talk to. FCyberSecurity LLC " +
                "provides this app \"as is\", makes no warranty about its fitness for any purpose, " +
                "and disclaims all liability for how it is used or for any loss, damage, or legal " +
                "consequence arising from that use, to the maximum extent the law allows. You also " +
                "confirm that you are 18 years of age or older; this app is not intended for minors.",
        OnboardingKey.CONSENT_ACCEPT to "I am 18 or older, and I have read and accept this",
        OnboardingKey.CONTINUE_BUTTON to "Continue",
        OnboardingKey.TEST_BUILD_BANNER to "TEST BUILD -- not for real secrets. You alone are responsible for what you send and receive.",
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
            "Esta aplicación borra los mensajes poco después de leerlos y no guarda registro de " +
                "lo que se dijo. Por eso, FCyberSecurity LLC no puede ver, recuperar, moderar, ni " +
                "entregar como prueba nada de lo que se envíe o reciba por esta app, bajo ninguna " +
                "circunstancia. TÚ, y solo tú, eres el único responsable de todo lo que envíes, " +
                "recibas o hagas usando esta app, y de con quién decidas hablar. FCyberSecurity " +
                "LLC ofrece esta app \"tal como está\", sin garantía de que sirva para ningún " +
                "propósito en particular, y no asume ninguna responsabilidad por el uso que se le " +
                "dé, ni por ninguna pérdida, daño o consecuencia legal que resulte de ese uso, " +
                "hasta el máximo que permita la ley. También confirmás que tenés 18 años o más; " +
                "esta app no está destinada a menores de edad.",
        OnboardingKey.CONSENT_ACCEPT to "Tengo 18 años o más, y leí y acepto esto",
        OnboardingKey.CONTINUE_BUTTON to "Continuar",
        OnboardingKey.TEST_BUILD_BANNER to "VERSIÓN DE PRUEBA -- no la uses para secretos reales. Tú, y solo tú, eres responsable de lo que envíes y recibas.",
    )

    fun t(lang: String, key: OnboardingKey): String = (if (lang == "es") es else en)[key]!!
}
