# Auditoría interna FCyber Chat — 26 dic 2026

Hecha por el equipo (no es una auditoría externa). Base: código en C:\Chat (v99 sin publicar) y la Dell revisada por SSH en modo solo lectura.

## 1. Cifrado de mensajes — BIEN
- Sesiones libsignal (X3DH/PQXDH con ML-KEM-1024 + doble ratchet). La sesión solo se abre si el bundle pasa `verifyHybridBundle`: firma Ed25519 **Y** ML-DSA-65, identidad fijada (TOFU), ventana de validez y anti-rollback (`lastIat`).
- Sealed sender de libsignal con raíz de confianza fijada en la app.
- Sobre post-cuántico (ML-KEM-1024 + HKDF + AES-256-GCM, v2 con prueba de origen ML-DSA-65 que no firma el contenido, para conservar la negabilidad).
- Modo estricto (`pq_enforce`) activo en el manifiesto: de un contacto con llave PQ fijada **se descarta** todo lo que no llegue en un sobre verificado, y el envío nunca cae a texto clásico. La bandera persiste y el manifiesto tiene anti-rollback.
- Repetir o reordenar: el ratchet rechaza los duplicados (`DuplicateMessageException` → descartado). Falsificar: falla el sealed sender o la prueba ML-DSA.
- Login al buzón con doble firma (clásica + ML-DSA).
- **Pendiente para el auditor externo:** revisar la combinación propia (formato del sobre, HKDF, contexto de las firmas); una instalación NUEVA acepta mensajes sin sobre hasta bajar el primer manifiesto (minutos).

## 2. Mensajes que desaparecen — BIEN, falta el análisis forense
- Abiertos: solo en memoria; los bytes se ponen a cero al vencer (`Disappear.remove/wipePeer`).
- Sin abrir: en SQLCipher cifrado, borrados a la hora.
- `FLAG_SECURE` (sin capturas ni miniatura en apps recientes), teclado en modo incógnito (`IME_FLAG_NO_PERSONALIZED_LEARNING`, toda la app), notificaciones sin contenido, sin respaldo en la nube (`allowBackup=false` + `data_extraction_rules`).
- Los temporales (foto, audio, video, archivo compartido) se borran al cerrarlos y al arrancar la app.
- **Arreglado hoy:** el nombre de un archivo recibido se limpia antes de escribirlo en caché.
- **Límite conocido:** las copias `String` que usa la interfaz para dibujar el texto quedan en memoria hasta que pasa el recolector de basura. Hace falta un análisis forense del teléfono real.

## 3. Servidor (la Dell) — RIESGOS
- El relay solo guarda en RAM (MemStore): no hay mensajes en disco. Ve: hora de envío, buzón de destino (sha256 de la identidad), tamaño. NO ve: quién envía (sealed sender + conexión anónima nueva por envío, por Tor), ni el contenido.
- Si alguien se apodera de la Dell: con las llaves del servidor puede emitir certificados de remitente, pero **no puede hacerse pasar por un contacto** (la identidad está fijada en cada teléfono y un cambio de llave se avisa). Puede negar el servicio y ver los metadatos de arriba.
- **Riesgos encontrados:**
  - Disco SIN cifrar (Windows 10 Home, sin BitLocker). Las llaves de confianza, TURN y onion están en texto plano. Mitigado por los permisos (solo SYSTEM y Administradores), pero quien se lleve la laptop las tiene.
  - `TRUST_ROOT_PRIV` está en la Dell, y el relay solo necesita la raíz PÚBLICA. Recomendado: guardar la privada fuera de línea y pasarle al relay solo la pública (cambio de código + mover un secreto: lo hace el dueño).
  - `C:\fcyber-stats` (estadísticas del juego, NO del chat): cualquier usuario puede modificar `sync.ps1`, que corre como SYSTEM cada 10 minutos → escalada local. `sync.key` legible por cualquier usuario. Hoy solo existe una cuenta local (admin), así que el riesgo práctico es bajo.
  - Tarea `FCyberApply` (SYSTEM) apunta a un `C:\fcyber-relay\upd\apply.ps1` que no existe: sobra.
  - SMB (445/139), RPC (135) y otros servicios de Windows escuchan en la red local. El firewall está activo y T-Mobile bloquea lo entrante, pero si no se usan, sobran.
- **CORREGIDO el mismo 26 dic (con "sí" del dueño):**
  - La raíz privada se sacó de la Dell: `trust.bat` ahora lleva `TRUST_ROOT_PUB` (la pública, que coincide con la fijada en la app) y el relay acepta esa forma (`ServerTrust` en protocol/sealed.ts; si el certificado del servidor no está firmado por esa raíz, el relay no arranca). La privada queda solo en el respaldo cifrado del USB (11 dic). Probado: una cuenta desechable inició sesión y recibió un certificado válido para la raíz de la app. El respaldo temporal se sobrescribió con datos al azar y se borró (en un disco sin cifrar puede quedar rastro físico: la solución de fondo es cifrar el disco). `rotar-llaves.ps1` y `gen-trust.mjs` solo nombran la variable.
  - `C:\fcyber-stats`: solo SYSTEM + Administradores (la sincronización sigue funcionando).
  - Tarea `FCyberApply` borrada (XML guardado).
  - SMB (LanmanServer) apagado y deshabilitado, más reglas del firewall que bloquean 139/445 TCP y 137/138 UDP de entrada.
  - Respaldos para deshacer en `C:\fcyber-relay\respaldo-relay-2026-12-26\` (ACL, XML de la tarea, estado de SMB, código anterior).
- **Bien:** SSH solo con llave e intercambio post-cuántico (mlkem768x25519); RDP y WinRM apagados; Defender al día; servicio onion con defensas PoW/DoS y límite de streams; Tor sin log; el archivo de paginación se borra al apagar; sin hibernación.

## 4. Tor y red — BIEN (con un arreglo hoy)
- Relay, búsqueda de bundles, envíos, actualizaciones y descarga del APK: todo por el Tor embebido. `TorHttp` nunca cae a conexión directa.
- **Arreglado hoy (fail closed):** si Tor no logra crearse, los clientes del relay se niegan a resolver nombres, así que la app ni siquiera le pregunta al DNS de la compañía por la `.onion`.
- **Pendiente:** análisis de correlación por tiempos. Las conexiones listas de antemano (v99) separan el momento de abrir la conexión del de enviar, lo que no empeora la correlación.

## 5. Llamadas — clásicas, se dice honestamente
- WebRTC con `iceTransportsType = RELAY`: los teléfonos nunca se ven la IP entre sí; solo el TURN propio (VPS Hetzner) ve la IP de cada teléfono.
- La señalización (SDP con la huella DTLS) viaja por el canal E2EE, así que el TURN no puede meterse en medio ni ver el contenido (DTLS-SRTP de punta a punta).
- **Límite:** DTLS-SRTP usa intercambio de claves clásico (no post-cuántico), y las llamadas NO van por Tor.

## 6-9. Actualizaciones, código Android, servidor, librerías — BIEN
- Manifiesto con doble firma (Ed25519 + ML-DSA-65), sha256 del APK, anti-rollback y misma llave de firma.
- Componentes no exportados salvo la actividad principal (enlaces de invitación); FileProvider solo sobre caché y sin exportar; texto plano solo hacia `.onion`.
- Relay: límite de velocidad por conexión; **hoy:** cierre de conexiones anónimas sin login a los 6 minutos (probado en la Dell: 360 s).
- Dependencias: control automático; **hoy:** semver 7.8.6 (GHSA-rfgr-cjwv-66j6). 235/235 pruebas.

## Segunda vuelta (26 dic, después de publicar v99)
1. **Relay — memoria sin tope en bytes (ALTA, arreglado en el código).** Cada buzón aceptaba 500 mensajes de hasta 1.5 MB (~750 MB en RAM), y cualquiera puede crear cuentas y llenarlas de forma anónima: con una docena se agotaban los 16 GB de la Dell, el relay se caía y se perdían los mensajes en espera de todos. Ahora hay tope de 64 MB por buzón y 2 GB en total (`MAX_INBOX_BYTES`, `MAX_TOTAL_QUEUE_BYTES`); al llegar al tope el relay responde `queue_full` y la app muestra el envío como fallido. Prueba T13b. Límite que queda: un atacante con muchas cuentas aún puede llenar el tope global (los envíos fallan un rato), pero ya no tumba el servidor.
2. **App — foto recibida decodificada sin límite (MEDIA, arreglado).** Un PNG de menos de 900 KB y 30000×30000 píxeles pedía ~3.6 GB al abrirlo y cerraba la app: cualquier contacto o miembro de un grupo podía tumbarla. Ahora se lee primero el tamaño, se reduce a 2048 px como máximo y cualquier fallo (incluida la falta de memoria) se trata como "sin imagen".
3. **App — enlace de invitación sin confirmación (MEDIA, arreglado).** Tocar un enlace agregaba el contacto y le mandaba nuestro nombre sin preguntar, y la forma `fcyberchat://` la puede abrir cualquier página o app. Ahora sale "¿Agregar contacto?" con el nombre y un aviso; escanear dentro de la app no cambia.
4. **Actualizaciones (BAJA, endurecido).** Si el manifiesto firmado no traía la huella del APK, se instalaba sin comprobar. Ahora sin huella válida no se instala nada.
5. **Revisado y BIEN:** la app y el Tor embebido no escriben nada en el registro del sistema en la versión publicada (el log de Tor no se enlaza con logcat; WebRTC con log apagado); las llamadas solo se aceptan de contactos; el relay escucha solo en 127.0.0.1.

Estos arreglos de la app salieron en la v100 (26 dic); el del relay se aplicó en la Dell el mismo día.

## Tercera vuelta (26 dic, después de publicar v100)
1. **App — abrir un archivo recibido podía ofrecer instalar una app (ALTA, arreglado).** El tipo de archivo (MIME) lo decidía quien lo mandaba: un "factura.pdf" declarado como APK hacía que "Abrir" ofreciera el instalador, y esta app tiene el permiso de instalar (para sus propias actualizaciones). Ahora el tipo sale de la extensión del nombre ya limpio (lista fija) y nunca se abren instaladores (.apk/.apks/.xapk/.apkm/.aab/.dex), ni un ZIP que contenga `AndroidManifest.xml` o `classes.dex` aunque se llame .pdf. Pruebas `FileSafetyTest`. Sale en la próxima versión.
2. **TURN (VPS) — revisado, BIEN.** Credenciales solo para cuentas con sesión; coturn con 256 KB/s por sesión, 30 asignaciones por usuario y 200 en total, sin relay TCP, sin destinos privados/loopback, sin logs; firewall solo con los puertos necesarios. Límite que queda: cualquiera que cree una cuenta puede usar el TURN dentro de esos topes (consumo real hasta hoy < 1 GB de 20 TB).
3. **Grupos — revisado, BIEN.** La lista de miembros va firmada por el admin (clásica + ML-DSA) y se verifica antes de guardarse; solo el admin agrega o quita; un mensaje de grupo solo se acepta de un miembro verificado con la llave que firmó el admin.
4. **Publicado en la v101** (26 dic).
5. **Compilación:** tres íconos usaban `?attr/colorControlNormal`, que rompía `verifyReleaseResources` en una compilación limpia; se quitó (Compose les pone su color).

## Cuarta vuelta (26 dic, después de publicar v101)
1. **WebRTC desactualizado (ALTA, cambiado en el código, FALTA PROBAR LLAMADAS).** `io.getstream:stream-webrtc-android` 1.3.10 no se actualiza desde el 11 sep 2025: más de un año de parches de seguridad de WebRTC/Chromium sin aplicar, en código (decodificadores de audio/video, SCTP) al que llega cualquiera que te llame. Solo los contactos pueden llamar, lo que acota el riesgo, pero un contacto malicioso o con el teléfono comprometido podría aprovecharlo. Cambiado a `io.github.webrtc-sdk:android` 150.7871.10 (Chromium M150, 8 dic 2026, misma API `org.webrtc`); huellas comprobadas contra Maven Central. La derivación de la llave del cifrado extra de las llamadas se fija en PBKDF2 (la que usaba la librería anterior) para que una llamada entre una app vieja y una nueva siga funcionando. **No se publica hasta probar en 2 teléfonos:** llamada de voz, videollamada, llamada grupal, y llamada entre una app vieja (v101) y una nueva.
2. **Revisado y BIEN:** solo la actividad principal está exportada (enlaces de invitación); `FLAG_SECURE` en la pantalla principal y en la de llamada; los mensajes no se pueden copiar al portapapeles; la llave de SQLCipher la envuelve una llave del Keystore (StrongBox o TEE, solo con el teléfono desbloqueado) y las preferencias viven dentro de la base cifrada; el lector de mensajes acota tamaño mínimo y máximo por tipo y descarta lo mal formado sin romperse; un desconocido solo entra como contacto presentando un pase de invitación vigente.
3. **Para más adelante (BAJA):** SQLCipher 4.19.1 → 4.22.0 y Bouncy Castle 1.86 → 1.87 tienen versiones nuevas; actualizarlas requiere probar la base en un teléfono real.

## Prueba en teléfonos y v102 (26 dic)
- La primera versión con WebRTC M150 cerraba la app en TODA llamada: la librería vieja declaraba `ACCESS_NETWORK_STATE` en su manifiesto y la nueva no. Agregado a la app; llamadas S25 (app vieja v99) ↔ Moto G 5G 2024 (librería nueva) probadas en los dos sentidos. **Publicado en la v102.** Falta probar videollamada y llamada grupal.

## Quinta vuelta (26 dic, después de publicar v102)
1. **Registros de WebRTC en logcat (BAJA, no se puede arreglar desde la app; documentado).** WebRTC M150 escribe ~900 líneas por llamada (estado de la conexión, audio, servidor TURN) en el registro del teléfono. Causa verificada en el código fuente (livekit/libwebrtc m150_release, `rtc_base/logging.cc`): la salida a logcat se decide con `LoggingConfig::debug_severity()` (por defecto INFO), y la única función que expone la API Java de esta versión (`enableLogToDebugOutput`, que llama a `LogToDebug`) solo cambia la variable vieja `g_dbg_sev`. Inyectar un `Loggable` tampoco lo evita. Atenuantes: WebRTC tapa las IP ("46.62.198.x", "127.0.0.x"); en Android el registro de una app no lo pueden leer otras apps (solo por depuración USB o en un informe de errores); la parte Java de WebRTC sí queda en silencio. Revisar en cada actualización de WebRTC: la rama principal ya tiene `JNI_Logging_Initialize` para configurarlo.

## Sexta vuelta (26 dic)
1. **Nombre enviado por otra persona sin limpiar (MEDIA, arreglado).** El nombre que llega en la presentación (intro) y en una solicitud de mensaje solo se le recortaban espacios: un contacto, o un desconocido que pide chatear, podía usar caracteres invisibles (U+200B) o de dirección (U+202E) para parecerse a otro contacto y saltarse el aviso de nombre repetido. Ahora pasa por `Primitives.cleanForeignAlias` (las mismas reglas que el QR y los grupos: sin controles, formato, privados ni sin asignar; máximo 32). Pruebas `ForeignAliasTest`. Sale en la próxima versión.
2. **Revisado y BIEN:** los nombres del QR y de los grupos ya se validaban; los pases de invitación son de 32 bytes al azar, se marcan como usados, vencen y se pueden revocar todos ("Cambiar mi link"), y sin pase vigente solo queda una solicitud; los temporales de audio/video tienen nombre al azar en la caché privada; las notificaciones no muestran nombres ni contenido ("Tienes un mensaje nuevo", "Llamada entrante").
3. **Para que decida el dueño:** con el teléfono bloqueado, la pantalla de llamada entrante muestra el nombre del contacto (como un teléfono normal), aunque la notificación no lo muestre.

## Séptima vuelta (27 dic, después de publicar v103)
1. **Relay — sin tope de conexiones abiertas a la vez (MEDIA, arreglado en el código, FALTA COPIAR A LA DELL).** Cada conexión gasta memoria y un descriptor de archivo; por la onion cualquiera podía abrir miles y mandar algo de vez en cuando para que no las cerrara el corte por inactividad. Ahora hay un máximo de 5000; pasado eso, la conexión nueva se cierra al instante con 1013 ("probá más tarde") sin trabajo previo. Prueba T40; servidor 237/237.
2. **App — reacción recibida sin revisar (BAJA, arreglado).** Ya tenía tope de 32 bytes, pero se mostraba tal cual: alguien podía mandar texto ("PAGA") o caracteres invisibles o de dirección al lado de un mensaje. Ahora solo se aceptan emoji (o vacío = quitar la reacción); se descartan letras, espacios, controles, cambios de dirección y caracteres privados o sin asignar. Emoji compuestos, tonos de piel, banderas y teclas numéricas siguen funcionando. Prueba `ReactionCheckTest`.
3. **Revisado y BIEN:** recibos, "visto" y reacciones validan su tamaño en el decodificador; el borrado del chat desde el otro lado es la función "borrar para ambos" (solo 1:1; el de grupo se descarta); sin respaldo en la nube ni transferencia entre equipos (`allowBackup=false` y reglas que excluyen todo); solo `*.onion` puede ir sin TLS; el FileProvider solo comparte la caché, archivo por archivo; el relay ya cortaba conexiones anónimas inactivas (6 min) y limita 20 pedidos/s por conexión. Lo nuevo de la v103 (reintentos de llamada grupal) solo actúa con miembros verificados del grupo y está acotado (3 reintentos por par).
4. **Proceso:** antes de cada publicación se corre `gradlew test testDebugUnitTest` (los módulos puros de Kotlin, como `core:wire`, usan la tarea `test`, no `testDebugUnitTest`).

## 10. Legal — abogado
AGPL cumplida (repo público). Pendiente: exportación de cifrado (BIS) y revisar que los textos de privacidad no prometan más de lo real (sobre todo con las llamadas).
