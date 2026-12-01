# FCyber -- install the FEMScanner agent on the relay server in PRIVATE-SERVER mode (2026-12-01)
#
# What it does (as Administrator / SYSTEM, from C:\fcyber-relay):
#   1. Tor hardening for the .onion: ControlPort on 127.0.0.1 with cookie auth (for the agent's
#      read-only health checks) + Tor's own onion-service DoS defenses. Every option is checked
#      with `tor --verify-config` first and dropped if this Tor build doesn't know it, so the
#      relay can never be left with a torrc that Tor refuses to start with.
#   2. A SECOND, client-only Tor (SocksPort 127.0.0.1:9150, own data dir) used ONLY by the agent,
#      so its reports never share a Tor instance with the .onion and never leave by clearnet.
#   3. The agent (C:\fcyber-relay\agente\FCyberMonitoreo.exe + codigo.txt) as a SYSTEM task at
#      boot with --servidor-privado (RAM only, read-only, no remote orders, no auto-update).
# Files expected next to this script: FCyberMonitoreo.exe, codigo.txt

$ErrorActionPreference = "Stop"
$base = "C:\fcyber-relay"
$tor  = "$base\tor-bundle\tor\tor.exe"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

# ---- 1. torrc for the .onion -------------------------------------------------------------
$torrc = Get-Content "$base\torrc" | Where-Object { $_ -notmatch '^\s*(ControlPort|CookieAuthentication|CookieAuthFile|HiddenServicePoW|HiddenServiceEnableIntroDoS|HiddenServiceMaxStreams)' }
$core = $torrc + @(
  "ControlPort 127.0.0.1:9051",
  "CookieAuthentication 1",
  "CookieAuthFile C:/fcyber-relay/control_auth_cookie"
)
# HiddenService* options must follow HiddenServiceDir, so they go at the end (one service only).
$optional = @(
  "HiddenServiceEnableIntroDoSDefense 1",
  "HiddenServicePoWDefensesEnabled 1",
  "HiddenServiceMaxStreams 50",
  "HiddenServiceMaxStreamsCloseCircuit 1"
)
function TorOk($lines) {
  $tmp = "$base\torrc.candidate"
  Set-Content $tmp $lines -Encoding ascii
  $ErrorActionPreference = "Continue"   # Tor writes to stderr; that must not abort the script
  & $tor --verify-config -f $tmp *> $null
  $ok = ($LASTEXITCODE -eq 0)
  Remove-Item $tmp -Force
  return $ok
}
if (-not (TorOk $core)) { throw "Tor rejects the ControlPort lines -- nothing changed" }
$final = $core
foreach ($o in $optional) {
  if (TorOk ($final + $o)) { $final += $o; Write-Output "torrc + $o" } else { Write-Output "torrc SKIP (this Tor does not support): $o" }
}
Copy-Item "$base\torrc" "$base\torrc.bak-agente" -Force
Set-Content "$base\torrc" $final -Encoding ascii

# ---- 2. second, client-only Tor for the agent ---------------------------------------------
Set-Content "$base\torrc-agente" @(
  "SocksPort 127.0.0.1:9150",
  "ClientOnly 1",
  "DataDirectory C:/fcyber-relay/tor-agente-data",
  "GeoIPFile C:/fcyber-relay/tor-bundle/data/geoip",
  "GeoIPv6File C:/fcyber-relay/tor-bundle/data/geoip6"
) -Encoding ascii
if (-not (TorOk (Get-Content "$base\torrc-agente"))) { throw "torrc-agente rejected" }
$launch = Get-Content "$base\launch.bat"
if (-not ($launch -match 'torrc-agente')) {
  Add-Content "$base\launch.bat" 'start "" /b "C:\fcyber-relay\tor-bundle\tor\tor.exe" -f "C:\fcyber-relay\torrc-agente"' -Encoding ascii
}

# ---- 3. the agent ------------------------------------------------------------------------
New-Item -ItemType Directory -Force "$base\agente" | Out-Null
Copy-Item "$here\FCyberMonitoreo.exe" "$base\agente\FCyberMonitoreo.exe" -Force
Copy-Item "$here\codigo.txt" "$base\agente\codigo.txt" -Force
icacls "$base\*" /reset /T /C /Q | Out-Null   # inherit SYSTEM + Administrators only
schtasks /create /tn FCyberMonitoreo /tr "`"$base\agente\FCyberMonitoreo.exe`" --servidor-privado" /sc onstart /ru SYSTEM /rl HIGHEST /f | Out-Null

# ---- restart relay + both Tors + agent -----------------------------------------------------
# via cmd: a "process not found" from taskkill must not abort the script (ErrorActionPreference Stop)
cmd /c "taskkill /im FCyberMonitoreo.exe /f & taskkill /im node.exe /f & taskkill /im tor.exe /f" 2>&1 | Out-Null
Start-Sleep 3
schtasks /run /tn FCyberRelay | Out-Null
Start-Sleep 20
schtasks /run /tn FCyberMonitoreo | Out-Null
Start-Sleep 5
Get-Process node, tor, FCyberMonitoreo -ErrorAction SilentlyContinue | Select-Object Name, Id | Format-Table -AutoSize
Write-Output "listo"
