package com.fcyber.chat.feature.settings

enum class SettingsKey {
    TITLE, LANG_LABEL, LANG_EN, LANG_ES, TTL_LABEL, TTL_20, TTL_30,
    APPEARANCE_LABEL, THEME_DARK, THEME_LIGHT, THEME_AUTO, ACCENT_LABEL,
    ALIAS_LABEL, ALIAS_HINT,
    // Legal & info section (owner 2026-11-30): original text, not copied from WhatsApp/Signal.
    // Covers the same topics they cover (terms/consent, privacy, help, feedback) but written for
    // THIS app's real traits (E2EE, disappearing messages, no record kept, no phone number, 18+).
    // A lawyer must review before the app is ever sold -- see memory chat-legal-bis-y-consentimiento.
    LEGAL_SECTION,
    TERMS_TITLE, TERMS_BODY,
    PRIVACY_TITLE, PRIVACY_BODY,
    HELP_TITLE, HELP_BODY,
    FEEDBACK_TITLE, FEEDBACK_BODY,
    // AGPL-3.0 compliance (owner 2026-12-01): the app is built on libsignal (AGPL), so every user must
    // be offered the complete source. This row explains it and opens the public repository.
    SOURCE_TITLE, SOURCE_BODY, SOURCE_OPEN,
    // Voluntary support (owner 2026-12-25): opens a web page with a one-time Stripe payment.
    // Nothing about the user travels: the page gets only the language.
    SUPPORT_TITLE, SUPPORT_BODY, SUPPORT_OPEN,
}

/** Public repository with the complete source of this app and its server (AGPL-3.0). */
const val SOURCE_CODE_URL = "https://github.com/constanzaconstanza115-hash/fcyber-chat"

/** Voluntary support page (one-time Stripe payment, any amount). Only the UI language is passed. */
fun supportUrl(lang: String): String = "https://fcybersecurity.com/apoyar-chat?lang=" + (if (lang == "es") "es" else "en")

object SettingsStrings {
    val en: Map<SettingsKey, String> = mapOf(
        SettingsKey.TITLE to "Settings",
        SettingsKey.ALIAS_LABEL to "Your name",
        SettingsKey.ALIAS_HINT to "This is what people see when they add you by QR",
        SettingsKey.LANG_LABEL to "Language",
        SettingsKey.LANG_EN to "English",
        SettingsKey.LANG_ES to "Español",
        SettingsKey.TTL_LABEL to "Delete messages after opening, in",
        SettingsKey.TTL_20 to "20 seconds",
        SettingsKey.TTL_30 to "30 seconds",
        SettingsKey.APPEARANCE_LABEL to "Appearance",
        SettingsKey.THEME_DARK to "Dark",
        SettingsKey.THEME_LIGHT to "Light",
        SettingsKey.THEME_AUTO to "Automatic",
        SettingsKey.ACCENT_LABEL to "Accent color",

        SettingsKey.LEGAL_SECTION to "Legal & info",
        SettingsKey.TERMS_TITLE to "Terms & consent",
        SettingsKey.TERMS_BODY to
            "By installing or using this app you accept these terms, and you confirm that you are " +
                "18 years of age or older. This app is not intended for minors.\n\n" +
                "The app deletes messages shortly after they are read and keeps no record of what " +
                "was said. Because of that, FCyberSecurity LLC cannot see, recover, moderate, or " +
                "provide as evidence anything sent or received through it, under any circumstance.\n\n" +
                "You alone are responsible for everything you send, receive, and do with this app, " +
                "and for who you choose to talk to. Do not use it for anything unlawful.\n\n" +
                "The app is provided \"as is\", with no warranty that it is fit for any particular " +
                "purpose. To the maximum extent the law allows, FCyberSecurity LLC accepts no " +
                "liability for the use of the app or for any loss, damage, or legal consequence " +
                "arising from that use.\n\n" +
                "This app does not connect to emergency services (911 and similar). We may suspend " +
                "or end the service; you may end it at any time by uninstalling the app.",

        SettingsKey.PRIVACY_TITLE to "Privacy",
        SettingsKey.PRIVACY_BODY to
            "We do not ask for your phone number, your real name, or access to your contacts. You " +
                "sign in with an alias and connect with people through a QR code or link.\n\n" +
                "Messages and calls are end-to-end encrypted: we cannot read or listen to them. " +
                "Messages delete themselves after you open them. If the other phone is offline, " +
                "the server holds the message only encrypted, in memory, for up to 1 hour.\n\n" +
                "Message contents use a hybrid post-quantum key exchange; authentication and the " +
                "network transport are still classical. This app has not had an independent " +
                "security audit yet.\n\n" +
                "Calls go through our own relay server, which can see the IP addresses of the " +
                "people on the call while it lasts (never what is said). It keeps no log: when " +
                "the call ends, nothing is saved. Messages go through Tor, so our server does " +
                "not see your IP address.\n\n" +
                "We do not sell, rent, or monetize your data -- we have no access to it. We do not " +
                "use third-party advertising or tracking.\n\n" +
                "If we ever change this policy, we will tell you inside the app.",

        SettingsKey.HELP_TITLE to "Help",
        SettingsKey.HELP_BODY to
            "Add a contact: share your QR code or invite link, or scan someone else's.\n\n" +
                "Disappearing messages: messages delete themselves a few seconds after they are " +
                "opened. You can change the timer under \"Delete messages after opening\".\n\n" +
                "Block someone: open the chat and choose Block; you will stop receiving their " +
                "messages.\n\n" +
                "Important -- there is no account recovery. If you lose or reset your phone, or " +
                "uninstall the app, your identity and your contacts are gone and cannot be " +
                "restored. This is on purpose, for your privacy.\n\n" +
                "Need help? Write to soporte@fcybersecurity.com",

        SettingsKey.FEEDBACK_TITLE to "Feedback & reporting",
        SettingsKey.FEEDBACK_BODY to
            "Ideas, questions, or something not working: soporte@fcybersecurity.com\n\n" +
                "Found a security flaw? Please report it to security@fcybersecurity.com so we can " +
                "fix it.",

        SettingsKey.SOURCE_TITLE to "Source code (AGPL)",
        SettingsKey.SOURCE_BODY to
            "This app is free software under the GNU Affero General Public License v3. You have " +
                "the right to get, study, modify and share its complete source code, including the " +
                "server. Anyone can check that it does what it says.",
        SettingsKey.SOURCE_OPEN to "View source code",

        SettingsKey.SUPPORT_TITLE to "Support FCyber Chat",
        SettingsKey.SUPPORT_BODY to
            "FCyber Chat is free. If it helps you, you can make a voluntary payment of any amount " +
                "to help keep the servers running. It opens a page in your browser; the app sends " +
                "nothing about you and the payment is not linked to your chat account. It gives no " +
                "extra features, is not tax deductible and is one-time (you are not charged again).",
        SettingsKey.SUPPORT_OPEN to "Support with a payment",
    )

    val es: Map<SettingsKey, String> = mapOf(
        SettingsKey.TITLE to "Configuración",
        SettingsKey.ALIAS_LABEL to "Tu nombre",
        SettingsKey.ALIAS_HINT to "Esto es lo que ve la gente cuando te agrega por QR",
        SettingsKey.LANG_LABEL to "Idioma",
        SettingsKey.LANG_EN to "English",
        SettingsKey.LANG_ES to "Español",
        SettingsKey.TTL_LABEL to "Borrar mensajes después de abrirlos, en",
        SettingsKey.TTL_20 to "20 segundos",
        SettingsKey.TTL_30 to "30 segundos",
        SettingsKey.APPEARANCE_LABEL to "Apariencia",
        SettingsKey.THEME_DARK to "Oscuro",
        SettingsKey.THEME_LIGHT to "Claro",
        SettingsKey.THEME_AUTO to "Automático",
        SettingsKey.ACCENT_LABEL to "Color de acento",

        SettingsKey.LEGAL_SECTION to "Legal e información",
        SettingsKey.TERMS_TITLE to "Términos y consentimiento",
        SettingsKey.TERMS_BODY to
            "Al instalar o usar esta app aceptás estos términos, y confirmás que tenés 18 años o " +
                "más. Esta app no está destinada a menores de edad.\n\n" +
                "La app borra los mensajes poco después de leerlos y no guarda registro de lo que " +
                "se dijo. Por eso, FCyberSecurity LLC no puede ver, recuperar, moderar, ni " +
                "entregar como prueba nada de lo que se envíe o reciba por ella, bajo ninguna " +
                "circunstancia.\n\n" +
                "Vos, y solo vos, sos responsable de todo lo que envíes, recibas y hagas con esta " +
                "app, y de con quién decidas hablar. No la uses para nada ilegal.\n\n" +
                "La app se ofrece \"tal como está\", sin garantía de que sirva para ningún " +
                "propósito en particular. Hasta el máximo que permita la ley, FCyberSecurity LLC " +
                "no asume ninguna responsabilidad por el uso de la app ni por ninguna pérdida, " +
                "daño o consecuencia legal que resulte de ese uso.\n\n" +
                "Esta app no conecta con servicios de emergencia (911 y similares). Podemos " +
                "suspender o terminar el servicio; vos podés terminarlo cuando quieras " +
                "desinstalando la app.",

        SettingsKey.PRIVACY_TITLE to "Privacidad",
        SettingsKey.PRIVACY_BODY to
            "No te pedimos número de teléfono, nombre real, ni acceso a tu agenda. Entrás con un " +
                "alias y te conectás con la gente por un código QR o un link.\n\n" +
                "Los mensajes y las llamadas van cifrados de extremo a extremo: no podemos leerlos " +
                "ni escucharlos. Los mensajes se autodestruyen al abrirlos. Si el otro teléfono " +
                "está apagado, el servidor guarda el mensaje solo cifrado, en memoria, hasta 1 " +
                "hora.\n\n" +
                "El contenido de los mensajes usa un intercambio de llaves poscuántico híbrido; la " +
                "autenticación y el transporte de red siguen siendo clásicos. Esta app todavía no " +
                "ha tenido una auditoría de seguridad independiente.\n\n" +
                "Las llamadas pasan por nuestro servidor de relevo, que puede ver las direcciones " +
                "IP de quienes están en la llamada mientras dura (nunca lo que se dice). No guarda " +
                "ningún registro: al terminar la llamada no queda nada. Los mensajes van por " +
                "Tor, así que nuestro servidor no ve tu dirección IP.\n\n" +
                "No vendemos, rentamos ni monetizamos tus datos -- no tenemos acceso a ellos. No " +
                "usamos publicidad ni rastreo de terceros.\n\n" +
                "Si alguna vez cambiamos esta política, te lo avisaremos dentro de la app.",

        SettingsKey.HELP_TITLE to "Ayuda",
        SettingsKey.HELP_BODY to
            "Agregar un contacto: compartí tu código QR o tu link de invitación, o escaneá el de " +
                "la otra persona.\n\n" +
                "Mensajes que se borran: los mensajes se eliminan solos unos segundos después de " +
                "abrirlos. Podés cambiar el tiempo en \"Borrar mensajes después de abrirlos\".\n\n" +
                "Bloquear a alguien: abrí el chat y elegí Bloquear; dejarás de recibir sus " +
                "mensajes.\n\n" +
                "Importante -- no hay recuperación de cuenta. Si perdés o reseteás el teléfono, o " +
                "desinstalás la app, tu identidad y tus contactos se pierden y no se pueden " +
                "recuperar. Es así a propósito, por tu privacidad.\n\n" +
                "¿Necesitás ayuda? Escribí a soporte@fcybersecurity.com",

        SettingsKey.FEEDBACK_TITLE to "Comentarios y reportes",
        SettingsKey.FEEDBACK_BODY to
            "Ideas, dudas o algo que no funciona: soporte@fcybersecurity.com\n\n" +
                "¿Encontraste una falla de seguridad? Reportala a security@fcybersecurity.com " +
                "así la podemos corregir.",

        SettingsKey.SOURCE_TITLE to "Código fuente (AGPL)",
        SettingsKey.SOURCE_BODY to
            "Esta app es software libre bajo la Licencia Pública General Affero de GNU v3. Tenés " +
                "derecho a obtener, estudiar, modificar y compartir su código fuente completo, " +
                "incluido el del servidor. Cualquiera puede comprobar que hace lo que dice.",
        SettingsKey.SOURCE_OPEN to "Ver código fuente",

        SettingsKey.SUPPORT_TITLE to "Apoya FCyber Chat",
        SettingsKey.SUPPORT_BODY to
            "FCyber Chat es gratis. Si te sirve, puedes hacer un pago voluntario de la cantidad que " +
                "quieras para ayudar a mantener los servidores. Se abre una página en tu navegador; " +
                "la app no manda ningún dato tuyo y el pago no queda ligado a tu cuenta del chat. No " +
                "da funciones extra, no es deducible de impuestos y es de una sola vez (no se vuelve a cobrar).",
        SettingsKey.SUPPORT_OPEN to "Apoyar con un pago",
    )

    fun t(lang: String, key: SettingsKey): String = (if (lang == "es") es else en)[key]!!
}
