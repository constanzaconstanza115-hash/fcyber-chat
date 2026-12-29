# "Transferir a teléfono nuevo" (CONSTRUIDO 2026-12-28, sin publicar)

> Estado: construido en el código (v109, sin publicar). Pruebas automáticas: formato (`MoveWireTest`),
> firmas y cifrado (`MoveCryptoTest`), almacén y borrado (`StoresContractTest`). Falta la prueba real
> con teléfonos. El nombre en la app es **"Transferir a teléfono nuevo"** (teléfono viejo, en Ajustes)
> y **"Transferir desde mi teléfono anterior"** (teléfono nuevo, en la bienvenida).
>
> Lo que se construyó difiere del diseño de abajo en estos puntos (decisiones de la auditoría):
> - **Grupos:** los avisos van 1:1 solo a los **contactos**. Un miembro de un grupo que no tiene a la
>   persona como contacto no la sigue. Si quien se muda es el admin, sus contactos lo aceptan como admin
>   con el uuid nuevo y el nuevo teléfono vuelve a firmar la lista; los miembros que no eran sus contactos
>   dejan de recibir la lista nueva (limitación conocida).
> - Al confirmar el teléfono nuevo, el viejo queda **marcado como transferido antes de nada**: aunque se
>   apague a mitad, al volver a abrir muestra "Esta cuenta se transfirió" y borra lo que quedó.
> - El borrado del viejo destruye la llave del Android Keystore que abre la base: lo que quede en el
>   disco ya no se puede leer.
> - Confirmación final obligatoria en el viejo: "El teléfono viejo dejará de funcionar con esta cuenta".
> - Un contacto con una app más vieja (v108 o anterior) vería el aviso como símbolos: por eso al publicar
>   conviene subir `min_version` a 109. Desde v109 cualquier registro de control desconocido se descarta.
> - Los avisos no se aceptan con fecha de más de 24 h en el futuro; el que entrega el aviso puede ser
>   cualquiera (la firma es lo que cuenta), así funciona la cadena A → B → C.

## Auditoría completa (28-29 dic 2026)

Prueba de punta a punta en un emulador con 3 usuarios de Android (contacto, teléfono viejo, teléfono
nuevo), dos mudanzas seguidas (A → B → C): el contacto siguió las dos, los mensajes llegaron en las dos
direcciones, el viejo quedó en "Esta cuenta se transfirió" con la base y la llave borradas.

Arreglado en la auditoría:
- Un contacto podía firmar una "mudanza" hacia la cuenta de OTRO contacto y hacer que ese otro apareciera
  con su nombre. Ahora el uuid nuevo tiene que ser desconocido (ni contacto, ni miembro de un grupo, ni
  visto antes salvo que el aviso lo mande el propio teléfono nuevo).
- Los mensajes sin abrir del que se mudó se borraban en el teléfono del contacto: ahora pasan al chat nuevo.
- El relay guarda los mensajes 1 hora: el nuevo reenvía el aviso cada hora (hasta 14 días) a quien no
  confirmó; el contacto confirma devolviendo el aviso.
- La confirmación del nuevo al viejo se reintenta hasta que sale; una confirmación tardía de un intento
  anterior también termina bien (con la cadena de ESE intento).
- El código de 6 dígitos ya no depende del idioma del teléfono.
- La pantalla final del viejo usa el idioma de la cuenta; "1 contacto" bien escrito; "Cancelar" siempre
  visible al recibir; toda la línea "Entiendo que…" marca la casilla.
- El servicio del viejo se apaga tras la transferencia (sin aviso "conectado").

Encontrado en la misma prueba, fuera de la transferencia (también arreglado):
- `SecureRandom.nextLong(límite)` no existe en Android 12-14: cada reconexión al relay cerraba la app.
- Si Android rechazaba reiniciar el servicio en segundo plano, la app se cerraba en bucle.
- La pantalla de inicio se rendía a los 20 s con un error fijo aunque la conexión llegara después.

## Diseño original (2026-12-28)

Fecha: 2026-12-28. Pedido del dueño: poder pasar la app y los contactos a otro teléfono. Al pasarla, la del teléfono viejo **deja de funcionar**: nunca dos teléfonos con la misma cuenta.

## Lo que hay hoy (verificado en el código)

- `allowBackup=false` + `data_extraction_rules.xml` excluyen todo. Ni nube ni transferencia de Google, Samsung o Apple.
- La identidad (`own_identity`: uuid, llave clásica, semilla PQ) está en la base SQLCipher. La llave de esa base está envuelta por el Android Keystore del teléfono, así que copiar los archivos no sirve.
- Relay (`packages/server/src/server.ts`, `auth.ts`):
  - La primera llave que usa un uuid es su dueña (`bindAccount`).
  - Una conexión nueva del mismo buzón **echa a la anterior** (cierre 4000).
  - El relay vive en RAM: tras reiniciarse, gana quien demuestre el certificado más viejo.

**Conclusión:** copiar la misma identidad a dos teléfonos no sirve.
- Los dos se echarían del relay uno al otro.
- Las sesiones Signal se desincronizarían.
- Tras un reinicio del relay, el teléfono viejo (certificado más viejo) le ganaría al nuevo.

## Decisión de diseño: identidad NUEVA + "aviso de mudanza" firmado

El teléfono nuevo **no recibe las llaves viejas**. Genera las suyas (uuid nuevo, llave clásica nueva, llave PQ nueva), como en cualquier instalación.

El teléfono viejo firma con su llave de identidad un **comprobante de mudanza**:

```
MOVED-v1 || uuid_viejo || uuid_nuevo || ik_nuevo || pqik_nuevo || fecha
firmado con: ik_viejo (XEdDSA) + llave PQ vieja (ML-DSA-65)
```

- Cada contacto ya tiene fijadas las llaves viejas (`contacts.pinned_ik` y `contacts.pinned_pqik`). Cuando recibe el comprobante:
  1. verifica las dos firmas
  2. reemplaza en su lista el uuid y las llaves viejas por los nuevos
  3. muestra en el chat: **"X se cambió de teléfono"**. Es transparencia: el contacto sabe que cambió, pero no tiene que volver a agregar ni a verificar.
- Desde ese momento, el contacto **ignora el uuid viejo**. Aunque el teléfono viejo siguiera prendido y sin borrarse, nadie le acepta mensajes. **La cuenta vieja muere en los teléfonos de los contactos, no en un servidor.**
- **No hay que cambiar nada en el relay** (la Dell queda igual).

## Paso a paso para el usuario

1. **Teléfono nuevo:** instalar FCyber Chat → en la bienvenida elegir **"Tengo FCyber Chat en otro teléfono"**. La app crea su identidad nueva, se registra en el relay y muestra un **QR**.
2. **Teléfono viejo:** Ajustes → **"Pasar a teléfono nuevo"**.
   - Pide el desbloqueo del teléfono (huella o PIN de Android), para que nadie con el teléfono en la mano se lleve la cuenta.
   - Aviso claro: "Este teléfono dejará de funcionar con esta cuenta".
   - Se escanea el QR del nuevo.
3. **Los dos muestran el mismo código de 6 dígitos.** El usuario confirma que coinciden. Así se frena a alguien que muestre un QR falso.
4. El viejo manda al nuevo el **paquete de mudanza**, cifrado:
   - como mensaje sellado normal, por el relay y por Tor
   - y además cifrado con un secreto de un solo uso que viene en el QR
   - el relay solo ve bytes cifrados
5. El nuevo confirma que lo recibió → el viejo manda el **aviso de mudanza** a cada contacto y a cada grupo, usando sus sesiones actuales.
6. **El viejo se borra entero** con el borrado seguro que ya existe y queda en una pantalla fija: "Esta cuenta se pasó a otro teléfono".
7. El nuevo muestra "Listo: N contactos, M grupos".

## Qué se pasa y qué no

| Se pasa | NO se pasa |
|---|---|
| Contactos: uuid, alias, apodo, llaves fijadas | Llaves de identidad viejas (se crean nuevas) |
| Grupos y sus miembros | Mensajes: igual se borran a los 20/30 s |
| Lista de bloqueados | Mensajes sin abrir y pendientes de envío (se avisa antes de pasar) |
| Perfil: alias, idioma, 20/30 s, tema y color | Sesiones Signal y prekeys (se crean nuevas) |
| El comprobante de mudanza (para reenviarlo) | Aceptación de términos (se aceptan de nuevo) |

## Casos difíciles

- **Un contacto estaba apagado y el relay se reinició** (el aviso se perdió):
  - El teléfono nuevo guarda el comprobante, nunca la llave vieja. En su primer mensaje a cada contacto que no confirmó, lo adjunta.
  - El contacto lo verifica con las llaves viejas fijadas y lo acepta.
  - Sirve igual si el contacto le escribe al uuid viejo y no recibe respuesta: el nuevo reenvía.
- **El viejo se queda sin batería a mitad del paso 5:** el nuevo ya tiene el comprobante y manda él los avisos (camino de respaldo).
- **Mudanzas seguidas** (A → B → C): el comprobante es una cadena, con un máximo de 5 eslabones, y el contacto la verifica entera.
- **Robo del teléfono desbloqueado:** quien tiene el teléfono abierto ya tiene la cuenta; la mudanza no empeora eso. Se exige además el desbloqueo de Android en el paso 2.
- **Grupos:** el aviso va dentro del grupo; cada miembro actualiza al integrante. Si el que se muda es el admin del grupo, sigue siéndolo con el uuid nuevo, porque lo dice el comprobante.
- **Teléfono perdido o reseteado:** **esto no lo resuelve**. Sin el teléfono viejo no hay quien firme. Es a propósito: no hay copia en ningún lado.

## Por qué así y no copiando la identidad

1. Nunca hay dos teléfonos con la misma llave: no hay peleas en el relay ni sesiones rotas.
2. La llave vieja nunca sale del teléfono viejo.
3. Aunque el viejo no se borrara (por ejemplo, si lo apagan a mitad), ya nadie le acepta mensajes.
4. Cero cambios en el relay ni en el servidor TURN.

## Cambios necesarios (cuando se construya)

- `core/wire`: dos tipos de mensaje nuevos, `MOVE_PAYLOAD` y `MOVED_NOTICE` (con la cadena de comprobantes).
- `core/crypto`: firmar y verificar el comprobante (XEdDSA + ML-DSA-65) y el código de 6 dígitos (SAS) derivado del secreto del QR.
- `core/store`:
  - exportar e importar contactos, grupos, bloqueados y perfil
  - una tabla para el comprobante propio
  - una tabla de "quién ya confirmó la mudanza"
  - migración de esquema
- `feature/onboarding`: la opción "Tengo FCyber Chat en otro teléfono".
- `feature/settings`: "Pasar a teléfono nuevo".
- Del lado del contacto: aceptar el aviso, reemplazar el contacto y mostrar "X se cambió de teléfono"; ignorar el uuid viejo.
- Revisar el tamaño máximo de mensaje del relay: un paquete con muchos contactos puede ocupar decenas de KB. Si no entra, se parte en trozos.
- Pruebas:
  - firmas válidas, inválidas y alteradas
  - cadena de mudanzas
  - aviso perdido y reenviado
  - corte a mitad del paso 5
  - grupo con admin que se muda
  - prueba real con 2 teléfonos
- Textos:
  - los términos dicen "no hay respaldo" y eso sigue siendo cierto, pero se agrega la mudanza (términos v5; ver si el abogado tiene que verlo)
  - la encuesta **no** lo promete hasta que esté publicado

## Legal

Usa la misma criptografía estándar que ya tiene la app; no cambia nada de BIS ni de OFAC.
