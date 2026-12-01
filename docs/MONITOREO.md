# Monitoring of the relay server (privacy-preserving)

Status (2026-12-01): **deployed on the relay server.** Verified after install: relay, onion Tor
and the agent's separate Tor running; the relay (8801), ControlPort (9051) and agent SOCKS (9150)
listen on 127.0.0.1 only; all four onion DoS options below were accepted by the installed Tor.
The server's SSH (admin access, LAN only) uses a hybrid post-quantum key exchange only
(`mlkem768x25519-sha256` / `sntrup761x25519`), keys only, no passwords.

## Goal

Detect configuration changes, network leaks and attacks on the relay server in near real time
**without creating metadata about users**. The relay itself already keeps nothing: it runs in
RAM, writes no logs and never reads peer addresses (`packages/server/test/no-logs.test.ts`).
Monitoring must not undo that.

## What is monitored (every 60 s)

| Check | How | Alert |
|---|---|---|
| Network leak | any process LISTENING on an address other than 127.0.0.1/::1: `node.exe`/`tor.exe` doing so is always an alert; for other programs, anything new compared with the set seen at agent start (Windows system services are the baseline) | `SERVIDOR_FUGA_RED` |
| Relay down | TCP connect to 127.0.0.1:8801 | `SERVIDOR_SERVICIO_CAIDO` / `_RECUPERADO` |
| Tor down | number of `tor.exe` processes (onion + agent channel) | same |
| SSH down | Windows service state | same |
| Onion not published | Tor ControlPort `GETINFO hs/service/desc/id/<onion>` | same |
| DoS on the onion | count of `HS_SERVICE_REND` circuits ≥ 300 | same |
| Config / code tampering | SHA-256 of torrc, launch.bat, trust.bat, sshd_config, authorized keys, relay `src/*.ts` | `SERVIDOR_CONFIG_CAMBIADA` |
| Logs appearing | any `*.log` (or `*log*.txt`) under `C:\fcyber-relay` | `SERVIDOR_ARCHIVO_LOG` |

## What is never collected or sent

- No IP addresses (of users, of Tor peers, or of the server itself).
- No inbox ids, message ids, sizes, or per-connection / per-user events or timestamps.
- No process list, hostname, Windows user name or network configuration (the device is
  reported as `servidor-privado`, OS as `Windows`).
- No file contents: only file names and hashes of the server's own code/config.

## How it reports

- Only through a **separate, client-only Tor instance** (`SocksPort 127.0.0.1:9150`,
  `torrc-agente`), not the Tor that publishes the onion service. If that Tor is unavailable,
  **nothing is sent** (no clearnet fallback; requests use `socks5h`, so even DNS goes via Tor).
- Alerts are sent once when a condition starts and once when it clears; a 6-hourly heartbeat
  carries only counters (relay ok, Tor processes, onion published, circuit counts).
- All state is in RAM. In this mode the agent writes nothing to disk.
- Read-only: no remote commands, no auto-update, no self-installed autostart. It runs as a
  SYSTEM task at boot from `C:\fcyber-relay\agente` (SYSTEM + Administrators only).

## Tor hardening that goes with it

`ControlPort 127.0.0.1:9051` with cookie authentication (local only) for the read-only checks,
plus Tor's onion-service DoS defenses when the installed Tor supports them (each option is
verified with `tor --verify-config` before being applied): `HiddenServiceEnableIntroDoSDefense`,
`HiddenServicePoWDefensesEnabled`, `HiddenServiceMaxStreams 50` + `...CloseCircuit 1`.

## Code

- Agent mode: `modo_servidor_privado()` in the FEMScanner agent (`agente.py`, flag
  `--servidor-privado`). The agent is a separate product; the relevant function is reproduced
  for review on request.
- Installer: `self-host/windows/instalar-agente-servidor.ps1`.
