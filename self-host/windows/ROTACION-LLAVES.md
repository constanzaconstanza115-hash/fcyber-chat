# FCyber Chat — servidor en Windows: instalación y rotación de llaves

Decisión del dueño (1 dic 2026): el servidor actual (Dell Inspiron 5558, Windows 10 Home, **sin TPM**)
**no cifra el disco**, porque sin TPM eso obliga a escribir una contraseña en cada arranque y el
servidor dejaría de volver solo tras un corte de luz. En su lugar se usa este **plan de rotación**.
A futuro: mover el servidor a un equipo con TPM (mini PC) y cifrar el disco.

## Por qué el robo del servidor NO expone los mensajes

Los mensajes viajan cifrados de punta a punta (post-cuántico). El servidor nunca tiene las llaves
para leerlos y guarda todo en memoria, sin logs. Quien se lleve la máquina se lleva:

- la **raíz de confianza** (`trust.bat`): podría firmar certificados de remitente falsos;
- la **identidad `.onion`** (`onion\`): podría hacerse pasar por el servidor.

Ninguna de las dos sirve para leer mensajes. Rotarlas las vuelve inútiles.

## Si roban el servidor (o sospechás que copiaron las llaves)

1. **Servidor nuevo o el mismo limpio**: instalarlo como abajo (o, si es el mismo y no lo robaron,
   saltar directo al paso 2).
2. En el servidor, como Administrador:
   `powershell -NoProfile -ExecutionPolicy Bypass -File C:\fcyber-relay\rotar-llaves.ps1`
   Al final imprime `TRUST_ROOT_PUB_B64` y `ONION_RELAY_URL`.
3. En la app (`android/app/src/main/kotlin/com/fcyber/chat/app/ChatSession.kt`), reemplazar esos
   dos valores, subir `versionCode`, compilar el **release** y publicar (ver la receta de publicación).
4. Avisar a los usuarios que actualicen. Los contactos se **re-emparejan** (escanear QR de nuevo),
   porque los buzones tienen que registrarse en el servidor nuevo; si no, al enviar sale `no_inbox`.

## Instalación en Windows (sin Docker)

Todo vive en `C:\fcyber-relay\`, con permisos **solo SYSTEM + Administradores**:

| Ruta | Qué es |
|---|---|
| `node\` | Node v24.22.2 (zip oficial de nodejs.org) |
| `tor-bundle\` | Tor Expert Bundle (windows x86_64, de dist.torproject.org) |
| `relay\` | `packages/` + `package.json` + `package-lock.json` + `tsconfig.json` + `scripts/gen-trust.mjs`, con `npm ci --omit=dev` |
| `onion\` | identidad del servicio `.onion` (la crea Tor) |
| `torrc`, `launch.bat`, `trust.bat` | config de Tor, lanzador, llaves de confianza |
| `rotar-llaves.ps1` | este procedimiento |

Archivos de referencia en esta carpeta: `torrc`, `launch.bat`.

Pasos:

1. Copiar todo a `C:\fcyber-relay\` y correr `npm ci --omit=dev` dentro de `relay\` **en su ruta
   final** (los paquetes `@chat/*` son enlaces con ruta absoluta: si después se mueve la carpeta,
   se rompen y hay que volver a correr `npm ci`).
2. Permisos: `icacls C:\fcyber-relay /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F"`
   y después `icacls "C:\fcyber-relay\*" /reset /T /C /Q`.
3. Tarea de arranque: `schtasks /create /tn FCyberRelay /tr "C:\fcyber-relay\launch.bat" /sc onstart /ru SYSTEM /rl HIGHEST /f`.
4. Generar llaves con `rotar-llaves.ps1` (sirve también para la primera vez).
5. Energía (laptop): no dormir ni con la tapa cerrada (`powercfg ... LIDACTION 0`, `standby-timeout-ac 0`).
