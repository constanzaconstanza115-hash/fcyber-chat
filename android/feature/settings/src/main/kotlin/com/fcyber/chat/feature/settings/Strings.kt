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
        SettingsKey.TERMS_TITLE to "Terms of use",
        SettingsKey.TERMS_BODY to
            "Last updated: December 29, 2026 (v5). FCyber Chat is provided by FCYBERSECURITY LLC, " +
                "New York, USA (\"we\").\n\n" +
                "1. Acceptance and age. By installing or using the app you accept these terms and " +
                "the Privacy policy. You must be 18 or older.\n\n" +
                "2. The service. The app is free. We may change, pause or end the service, or any " +
                "feature, at any time. It may stop working and messages may not arrive. It does " +
                "not connect to emergency services (911 or similar).\n\n" +
                "3. Your responsibility. You alone are responsible for what you send, receive and " +
                "do with the app, and for who you talk to. Messages and calls are end-to-end " +
                "encrypted, so we cannot see, moderate, recover or hand over their content.\n\n" +
                "4. Prohibited use. Do not use the app for anything illegal, including: material " +
                "that sexually exploits minors; threats, harassment or extortion; fraud or scams; " +
                "spam; malware; or attacks on the service or on other people. If you receive such " +
                "content, you can report it to the police (in the USA, child sexual abuse " +
                "material can be reported to NCMEC at report.cybertip.org). You can also write " +
                "to us. We may stop providing the service to any account that breaks these " +
                "terms or the law; since we do not know who you are, we could only do that for a " +
                "specific account if someone gives us its contact code.\n\n" +
                "5. Export and sanctions. The app contains encryption. You must comply with the " +
                "export control and sanctions laws of the USA and of your country. You may not " +
                "use the app if you are on a US sanctions list, or for any purpose those laws " +
                "prohibit.\n\n" +
                "6. Free software. The app and its server are free software under the GNU AGPL " +
                "v3. That license governs the code; these terms govern the use of our " +
                "servers.\n\n" +
                "7. No warranty. The app is provided \"as is\", without warranties of any kind. " +
                "It has not had an independent security audit yet.\n\n" +
                "8. Limitation of liability. To the maximum extent the law allows, FCYBERSECURITY " +
                "LLC is not liable for any damage, loss or legal consequence arising from using, " +
                "or not being able to use, the app. If we were still found liable, the total will " +
                "not exceed what you paid us in the previous 12 months, or 50 US dollars if you " +
                "paid nothing. None of this limits liability for harm caused on purpose or by " +
                "gross negligence, or any liability the law does not allow to be limited.\n\n" +
                "9. Voluntary payments. Support payments are voluntary and one-time. They give no " +
                "extra features and are not tax deductible. If you were charged by mistake, write " +
                "to us.\n\n" +
                "10. Governing law. These terms are governed by the laws of the State of New " +
                "York, USA, and its courts have jurisdiction, unless the law of your country " +
                "requires otherwise.\n\n" +
                "11. Changes. If we change these terms, the app will tell you and ask you to " +
                "accept them again.\n\n" +
                "12. Other clauses. If any part of these terms is not valid, the rest still " +
                "applies. If the Spanish and English versions differ, the version in the " +
                "language in which you accepted these terms prevails.\n\n" +
                "Contact: soporte@fcybersecurity.com",

        SettingsKey.PRIVACY_TITLE to "Privacy policy",
        SettingsKey.PRIVACY_BODY to
            "Last updated: December 29, 2026 (v5). Responsible: FCYBERSECURITY LLC, New York, " +
                "USA. Contact: soporte@fcybersecurity.com\n\n" +
                "1. What we never ask for. No phone number, email, real name, account or " +
                "password. The app does not read your contacts or your location. No ads, no " +
                "analytics, no crash reporting and no Google services. We do not sell, rent or " +
                "share data about you; the only outside companies involved are the providers " +
                "named below, and only so the service works.\n\n" +
                "2. What stays on your phone. Your alias, contacts, messages and encryption keys " +
                "are kept only on your phone, in an encrypted database. Messages delete " +
                "themselves after they are opened, on the timer you choose. There is no cloud " +
                "backup: if you uninstall the app or lose your phone, everything is gone and " +
                "cannot be recovered. If you still have your phone, you can move your account to " +
                "a new one with \"Transfer to new phone\" (Settings): your contacts, groups, " +
                "blocked contacts and settings travel end-to-end encrypted from one phone to the " +
                "other through our server, which cannot read them; your contacts see that you " +
                "changed phones; and everything is erased from the old phone. Unopened messages " +
                "are not moved.\n\n" +
                "3. Messages. Messages are end-to-end encrypted (Signal protocol plus a hybrid " +
                "post-quantum key exchange). They reach our server only through the Tor network, " +
                "so the server does not see your IP address and does not know who sent each " +
                "message. The server is in the USA and keeps, only in memory (the program never " +
                "writes it to disk): a random identifier, your public keys, when you first and " +
                "last connected, and encrypted " +
                "messages waiting for a phone that is offline, for up to 1 hour. A delivered " +
                "message is deleted at once. The server writes no logs.\n\n" +
                "4. Calls and video calls. Calls are end-to-end encrypted, but they cannot travel " +
                "through Tor: they go through our own call server in Finland (hosted by " +
                "Hetzner). While a call lasts, that server sees the IP address of each person on " +
                "the call, so the people on the call do not see each other's IP. It never hears " +
                "what is said and keeps no record of calls.\n\n" +
                "5. Photos, videos and files. Before sending, photos and videos are cleaned of " +
                "hidden data such as the GPS location, the time they were taken and the phone " +
                "model (pictures sent as files too). If a photo or video is in a format that " +
                "cannot be cleaned, the app does not send it. Documents are sent as they are " +
                "and may contain hidden data, such as the author's name.\n\n" +
                "6. Updates. The app checks for and downloads updates only through Tor.\n\n" +
                "7. Our web pages. The page where you download the app or open an invitation " +
                "link is hosted by Railway, and our website by Cloudflare. Like any website, they " +
                "can see your IP address when you visit them. The invitation code goes after the " +
                "\"#\" in the link, and browsers do not send that part to the server.\n\n" +
                "8. Voluntary payments. They open a page in your browser. Stripe processes the " +
                "card and sees your payment details. The payment is not linked to your chat: the " +
                "app sends nothing about you.\n\n" +
                "9. Requests from authorities. We only hand over information when the law " +
                "requires it, and only what exists. We have no readable messages, names, phone " +
                "numbers, contacts, or IP addresses of messages.\n\n" +
                "10. Your rights. Because we cannot identify you, we cannot look up data about " +
                "you. You control your data on your phone: deleting a contact or uninstalling the " +
                "app deletes it. For any privacy question, write to us. If you live in the European " +
                "Union or another place with data protection laws: the little we see (for " +
                "example, your IP address during a call) is used only because it is needed to " +
                "give you the service you ask for, and you can complain to your country's data " +
                "protection authority.\n\n" +
                "11. Security. We protect the servers, but no system is perfect. Some " +
                "parts, such as the network transport and calls, still use classical (not " +
                "post-quantum) cryptography, and the app has not had an independent audit " +
                "yet.\n\n" +
                "12. Minors. The app is only for people 18 and older.\n\n" +
                "13. Changes. If we change this policy, the app will tell you and ask you to " +
                "accept it again.",

        SettingsKey.HELP_TITLE to "Help",
        SettingsKey.HELP_BODY to
            "Add a contact: share your QR code or invite link, or scan someone else's.\n\n" +
                "Disappearing messages: messages delete themselves a few seconds after they are " +
                "opened. You can change the timer under \"Delete messages after opening\".\n\n" +
                "Block someone: open the chat and choose Block; you will stop receiving their " +
                "messages.\n\n" +
                "New phone: in Settings, \"Transfer to new phone\" moves your account while you " +
                "still have the old one.\n\n" +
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
        SettingsKey.TERMS_TITLE to "Términos de uso",
        SettingsKey.TERMS_BODY to
            "Última actualización: 29 de diciembre de 2026 (v5). FCyber Chat lo ofrece " +
                "FCYBERSECURITY LLC, Nueva York, EE. UU. (\"nosotros\").\n\n" +
                "1. Aceptación y edad. Al instalar o usar la app aceptas estos términos y la " +
                "Política de privacidad. Debes tener 18 años o más.\n\n" +
                "2. El servicio. La app es gratis. Podemos cambiar, pausar o terminar el " +
                "servicio, o cualquier función, en cualquier momento. Puede dejar de funcionar y " +
                "los mensajes pueden no llegar. No conecta con servicios de emergencia (911 o " +
                "similares).\n\n" +
                "3. Tu responsabilidad. Solo tú eres responsable de lo que envías, recibes y " +
                "haces con la app, y de con quién hablas. Los mensajes y las llamadas van " +
                "cifrados de extremo a extremo, así que no podemos ver, moderar, recuperar ni " +
                "entregar su contenido.\n\n" +
                "4. Uso prohibido. No uses la app para nada ilegal, por ejemplo: material de " +
                "explotación sexual de menores; amenazas, acoso o extorsión; fraudes o estafas; " +
                "spam; programas maliciosos; o ataques al servicio o a otras personas. Si recibes " +
                "ese tipo de contenido, puedes denunciarlo a la policía (en EE. UU., el material " +
                "de abuso sexual infantil se denuncia a NCMEC en report.cybertip.org). También " +
                "puedes escribirnos. Podemos dejar de dar el servicio a cualquier cuenta que " +
                "viole estos términos o la ley; como no sabemos quién eres, solo podríamos " +
                "hacerlo con una cuenta concreta si alguien nos da su código de contacto.\n\n" +
                "5. Exportación y sanciones. La app contiene cifrado. Debes cumplir las leyes de " +
                "control de exportaciones y de sanciones de EE. UU. y de tu país. No puedes usar " +
                "la app si estás en una lista de sanciones de EE. UU., ni para fines que esas " +
                "leyes prohíban.\n\n" +
                "6. Software libre. La app y su servidor son software libre bajo la licencia GNU " +
                "AGPL v3. Esa licencia rige el código; estos términos rigen el uso de nuestros " +
                "servidores.\n\n" +
                "7. Sin garantía. La app se ofrece \"tal como está\", sin garantías de ningún " +
                "tipo. Todavía no ha tenido una auditoría de seguridad independiente.\n\n" +
                "8. Límite de responsabilidad. Hasta el máximo que permita la ley, FCYBERSECURITY " +
                "LLC no responde por ningún daño, pérdida o consecuencia legal que resulte de " +
                "usar la app, o de no poder usarla. Si aun así se nos considerara responsables, " +
                "el total no pasará de lo que nos hayas pagado en los 12 meses anteriores, o de " +
                "50 dólares estadounidenses si no pagaste nada. Nada de esto limita la " +
                "responsabilidad por daños causados a propósito o por negligencia grave, ni la " +
                "que la ley no permita limitar.\n\n" +
                "9. Pagos voluntarios. Los pagos de apoyo son voluntarios y de una sola vez. No " +
                "dan funciones extra y no son deducibles de impuestos. Si te cobraron por error, " +
                "escríbenos.\n\n" +
                "10. Ley aplicable. Estos términos se rigen por las leyes del Estado de Nueva " +
                "York, EE. UU., y sus tribunales son los competentes, salvo que la ley de tu país " +
                "exija otra cosa.\n\n" +
                "11. Cambios. Si cambiamos estos términos, la app te avisará y te pedirá que los " +
                "aceptes de nuevo.\n\n" +
                "12. Otras cláusulas. Si alguna parte de estos términos no fuera válida, el resto " +
                "sigue vigente. Si la versión en español y la inglesa no coinciden, vale la del " +
                "idioma en que aceptaste estos términos.\n\n" +
                "Contacto: soporte@fcybersecurity.com",

        SettingsKey.PRIVACY_TITLE to "Política de privacidad",
        SettingsKey.PRIVACY_BODY to
            "Última actualización: 29 de diciembre de 2026 (v5). Responsable: FCYBERSECURITY " +
                "LLC, Nueva York, EE. UU. Contacto: soporte@fcybersecurity.com\n\n" +
                "1. Lo que nunca pedimos. Ni número de teléfono, ni correo, ni nombre real, ni " +
                "cuenta, ni contraseña. La app no lee tu agenda ni tu ubicación. Sin publicidad, " +
                "sin analíticas, sin informes de fallos y sin servicios de Google. No vendemos, " +
                "alquilamos ni compartimos datos tuyos; las únicas empresas externas que " +
                "intervienen son los proveedores que se nombran abajo, y solo para que el " +
                "servicio funcione.\n\n" +
                "2. Lo que queda en tu teléfono. Tu alias, tus contactos, tus mensajes y tus " +
                "llaves de cifrado se guardan solo en tu teléfono, en una base de datos cifrada. " +
                "Los mensajes se borran solos después de abrirlos, en el tiempo que elijas. No " +
                "hay copia en la nube: si desinstalas la app o pierdes el teléfono, todo se " +
                "pierde y no se puede recuperar. Si todavía tienes el teléfono, puedes pasar tu " +
                "cuenta a uno nuevo con «Transferir a teléfono nuevo» (Ajustes): tus contactos, " +
                "grupos, contactos bloqueados y ajustes viajan cifrados de extremo a extremo de un " +
                "teléfono al otro a través de nuestro servidor, que no puede leerlos; tus contactos " +
                "ven que te cambiaste de teléfono, y todo se borra del teléfono anterior. Los " +
                "mensajes sin abrir no pasan.\n\n" +
                "3. Mensajes. Los mensajes van cifrados de extremo a extremo (protocolo Signal más " +
                "un intercambio de llaves poscuántico híbrido). Llegan a nuestro servidor solo " +
                "por la red Tor, así que el servidor no ve tu dirección IP ni sabe quién envió " +
                "cada mensaje. El servidor está en EE. UU. y guarda, solo en memoria (el programa " +
                "nunca lo escribe en disco): un identificador aleatorio, tus llaves públicas, " +
                "cuándo te conectaste por primera y por última vez, y los mensajes cifrados que esperan a un teléfono apagado, hasta 1 " +
                "hora. Un mensaje entregado se borra al instante. El servidor no escribe " +
                "registros.\n\n" +
                "4. Llamadas y videollamadas. Las llamadas van cifradas de extremo a extremo, pero " +
                "no pueden viajar por Tor: pasan por nuestro propio servidor de llamadas en " +
                "Finlandia (alojado en Hetzner). Mientras dura la llamada, ese servidor ve la " +
                "dirección IP de cada participante, para que los participantes no vean la IP del " +
                "otro. Nunca escucha lo que se dice y no guarda registro de las llamadas.\n\n" +
                "5. Fotos, videos y archivos. Antes de enviarlos, a las fotos y los videos se les " +
                "borran los datos ocultos, como la ubicación GPS, la hora en que se tomaron y el " +
                "modelo del teléfono (también a las fotos enviadas como archivo). Si una foto o un " +
                "video está en un formato que no se puede limpiar, la app no lo envía. Los " +
                "documentos se envían tal cual y pueden llevar datos ocultos, como el nombre del " +
                "autor.\n\n" +
                "6. Actualizaciones. La app busca y descarga las actualizaciones solo por Tor.\n\n" +
                "7. Nuestras páginas web. La página donde descargas la app o abres un enlace de " +
                "invitación está alojada en Railway, y nuestra web en Cloudflare. Como cualquier " +
                "web, pueden ver tu dirección IP cuando las visitas. El código de invitación va " +
                "después del \"#\" del enlace, y los navegadores no envían esa parte al " +
                "servidor.\n\n" +
                "8. Pagos voluntarios. Se abren en una página de tu navegador. Stripe procesa la " +
                "tarjeta y ve los datos del pago. El pago no queda ligado a tu chat: la app no " +
                "envía nada sobre ti.\n\n" +
                "9. Pedidos de autoridades. Solo entregamos información cuando la ley lo exige, y " +
                "solo la que existe. No tenemos mensajes legibles, nombres, teléfonos, contactos " +
                "ni direcciones IP de los mensajes.\n\n" +
                "10. Tus derechos. Como no podemos identificarte, no podemos buscar datos tuyos. " +
                "Tú controlas tus datos en tu teléfono: al borrar un contacto o desinstalar la " +
                "app, se borran. Para cualquier duda de privacidad, escríbenos. Si vives en la " +
                "Unión Europea u otro lugar con leyes de protección de datos: lo poco que vemos " +
                "(por ejemplo, tu dirección IP durante una llamada) se usa solo porque hace falta " +
                "para darte el servicio que pides, y puedes reclamar ante la autoridad de " +
                "protección de datos de tu país.\n\n" +
                "11. Seguridad. Protegemos los servidores, pero ningún sistema es perfecto. Algunas partes, como el transporte de red y las llamadas, todavía usan " +
                "criptografía clásica (no poscuántica), y la app aún no ha tenido una auditoría " +
                "independiente.\n\n" +
                "12. Menores. La app es solo para personas de 18 años o más.\n\n" +
                "13. Cambios. Si cambiamos esta política, la app te avisará y te pedirá que la " +
                "aceptes de nuevo.",

        SettingsKey.HELP_TITLE to "Ayuda",
        SettingsKey.HELP_BODY to
            "Agregar un contacto: comparte tu código QR o tu link de invitación, o escanea el de " +
                "la otra persona.\n\n" +
                "Mensajes que se borran: los mensajes se eliminan solos unos segundos después de " +
                "abrirlos. Puedes cambiar el tiempo en \"Borrar mensajes después de abrirlos\".\n\n" +
                "Bloquear a alguien: abre el chat y elige Bloquear; dejarás de recibir sus " +
                "mensajes.\n\n" +
                "Teléfono nuevo: en Ajustes, «Transferir a teléfono nuevo» pasa tu cuenta mientras " +
                "todavía tengas el teléfono anterior.\n\n" +
                "Importante -- no hay recuperación de cuenta. Si pierdes o reseteas el teléfono, o " +
                "desinstalas la app, tu identidad y tus contactos se pierden y no se pueden " +
                "recuperar. Es así a propósito, por tu privacidad.\n\n" +
                "¿Necesitas ayuda? Escribe a soporte@fcybersecurity.com",

        SettingsKey.FEEDBACK_TITLE to "Comentarios y reportes",
        SettingsKey.FEEDBACK_BODY to
            "Ideas, dudas o algo que no funciona: soporte@fcybersecurity.com\n\n" +
                "¿Encontraste una falla de seguridad? Repórtala a security@fcybersecurity.com " +
                "así la podemos corregir.",

        SettingsKey.SOURCE_TITLE to "Código fuente (AGPL)",
        SettingsKey.SOURCE_BODY to
            "Esta app es software libre bajo la Licencia Pública General Affero de GNU v3. Tienes " +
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
