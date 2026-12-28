# Auditoría 10ª vuelta (28 dic 2026): librerías + mensajes que llegan de afuera

Solo lectura: **no se cambió nada en la app**.

## 1. Librerías

Versiones comparadas con Maven Central, crates.io y el repo de Signal. Fallos buscados en OSV y en los avisos de GitHub.

| Librería | En la app | Última | Fallos conocidos en la versión de la app |
|---|---|---|---|
| libsignal | 0.106.1 | 0.110.0 (18 dic) | 0 en OSV y 0 avisos de GitHub. Hay que subir el servidor Node a la vez |
| BouncyCastle | 1.86 | 1.87 (11 nov) | 0 |
| SQLCipher | 4.19.1 (SQLite 3.53.4) | 4.22.0 (SQLite 3.55.0) | No aplican: el desbordamiento de 3.54.1 es solo de 32 bits (la app es arm64) y el de 3.55.0 es SQL hostil (la app no ejecuta SQL de afuera) |
| OkHttp | 5.5.1 | 5.5.1 | 0 |
| WebRTC | 150.7871.10 | 150.7871.10 | al día |
| zxing | 3.5.4 | 3.6.0 (19 dic) | 0 |
| coroutines | 1.10.2 | 1.12.0-rc01 (rc) | 0 |
| **Tor (tor-kmp 0.2.1 → Arti 0.47 = Arti 2.7.0, 1 oct)** | **2.7.0** | **Arti 2.9.0 (1 dic)** | **Le faltan los arreglos de seguridad de 2.8 y 2.9** |

### HALLAZGO MEDIO: la librería de Tor está atrasada y un fallo de Arti cierra la app entera

- `io.github.androidpoet:tor` 0.2.1:
  - un solo desarrollador, 6 estrellas
  - sin cambios desde el 27 oct
  - trae `arti-client =0.47.0`
- `native/Cargo.toml` tiene `panic = "abort"` y no usa `catch_unwind`. **Cualquier panic de Arti cierra el proceso entero de la app**, no solo Tor.
- Arreglos que faltan y afectan a un cliente:
  - **TROVE-2026-073** (2.9.0): panic en dirmgr por las fechas de validez del consenso. Puede cerrar la app.
  - **2.8.0**: un lote de RUSTSEC por operaciones de tiempo no constante en dependencias criptográficas (riesgo de canal lateral por tiempos).
  - 2.8.0: webpki actualizado.
- No aplican:
  - TROVE-2026-070: puentes (la app no usa puentes)
  - TROVE-2026-069: servicios onion con PoW (la app es cliente)
  - curve25519-dalek AVX512: solo x86
  - secmem-proc: solo Windows
- **No hay fuga de datos:** Tor falla cerrado (está verificado desde el 26 dic). El riesgo es que la app se cierre o pierda la conexión.

**Opciones:**
1. **(Recomendada) Compilar nosotros la librería con Arti 0.49 (= 2.9.0).**
   - Copia del código de tor-kmp (licencia MIT) con `arti-client =0.49.0`.
   - Compilado con cargo-ndk dentro de Docker; esta PC no tiene Rust.
   - Solo arm64.
   - Probar el arranque de Tor y una llamada en 2 teléfonos.
   - Revisar en cada auditoría.
2. Pedirle al autor que actualice. Es un mensaje público en GitHub, así que necesita el "sí" del dueño. Puede tardar o no pasar nunca.
3. Esperar. Mientras tanto el riesgo es un cierre de la app, sin fuga.

### Menor: actualizaciones de rutina (en la próxima versión, con 2 semanas de antigüedad)

- SQLCipher 4.22.0
- BouncyCastle 1.87
- zxing 3.6.0
- libsignal 0.110.0, junto con el servidor Node; requiere probar con la app vieja y la nueva

## 2. Mensajes que llegan de afuera

Revisado: `FlatJson.kt`, `Primitives.kt`, `RelayWireV2.parseServerFrame`, los topes de `InnerWire` y `GroupWire`, y el bucle de entregas de `ChatSession`.

Está bien:
- JSON solo plano (sin anidar, así que no hay recursión), lectura lineal, devuelve null y nunca lanza excepción.
- `MAX_FRAME_CHARS` se mide antes de procesar.
- base64 canónico.
- Topes:
  - texto: 4000 caracteres
  - meta: 1 KB
  - foto y voz: 900 KB
  - archivo y video: 1.3 MB
  - grupo: 50 miembros, registro de 16 KB
  - recibos: 32
  - reacción: 32 bytes y solo emoji
- Nombres de terceros limpiados con `cleanForeignAlias`.
- El bucle de entregas atrapa cualquier error sin cerrar la app.

Menores (sin arreglar, a decidir):
- `FlatJson` acepta `\u-001` o `\u+0FF` porque `toIntOrNull(16)` admite signo. Debería exigir 4 dígitos hexadecimales. No es explotable.
- Si `handleDelivery` lanza una excepción, el mensaje no se confirma y el relay lo reenvía en cada reconexión hasta que caduca. Se corta solo en la mayoría de los casos: la segunda vez ya no se puede descifrar y se confirma. Gasta un poco de batería.
- OkHttp no pone tope a lo que recibe por WebSocket. Un relay comprometido podría mandar un mensaje enorme y agotar la memoria (cierre). El relay es propio; es una defensa extra opcional.
