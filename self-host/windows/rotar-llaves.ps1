# FCyber Chat -- ROTAR LLAVES DEL SERVIDOR (confianza + .onion)
#
# Cuándo usarlo: si sospechás que alguien copió las llaves del servidor (robo de la máquina,
# acceso indebido, malware). Genera llaves NUEVAS, así las viejas quedan inútiles.
#
# OJO: después de correrlo hay que publicar una versión nueva de la app con la nueva raíz de
# confianza y el nuevo .onion (ver ROTACION-LLAVES.md), y los contactos se re-emparejan.
#
# Correr en el servidor como Administrador (o por SSH con la cuenta administradora):
#   powershell -NoProfile -ExecutionPolicy Bypass -File C:\fcyber-relay\rotar-llaves.ps1

$ErrorActionPreference = "Stop"
$base = "C:\fcyber-relay"
$node = "$base\node\node.exe"

Write-Output "1/4 Deteniendo relay y Tor..."
taskkill /im node.exe /f 2>$null | Out-Null
taskkill /im tor.exe /f 2>$null | Out-Null
Start-Sleep -Seconds 2

Write-Output "2/4 Generando raíz de confianza NUEVA..."
Set-Location "$base\relay"
$out = & $node gen-trust.mjs 2>&1
$rp  = $out | Select-String "^TRUST_ROOT_PRIV="
$sp  = $out | Select-String "^TRUST_SERVER_PRIV="
$sc  = $out | Select-String "^TRUST_SERVER_CERT="
$pub = $out | Select-String "^ROOT_PUB_B64 = "
if (-not ($rp -and $sp -and $sc -and $pub)) { throw "gen-trust falló: $out" }
Set-Content "$base\trust.bat" @("@echo off", ("set " + $rp), ("set " + $sp), ("set " + $sc)) -Encoding ASCII

Write-Output "3/4 Borrando la identidad .onion vieja (Tor crea una nueva al arrancar)..."
Remove-Item "$base\onion\*" -Recurse -Force -ErrorAction SilentlyContinue

Write-Output "4/4 Reiniciando el servicio..."
icacls "$base\*" /reset /T /C /Q 2>$null | Out-Null
schtasks /run /tn FCyberRelay | Out-Null
Start-Sleep -Seconds 15
icacls "$base\*" /reset /T /C /Q 2>$null | Out-Null

Write-Output ""
Write-Output "=== LISTO. Pasale estos dos datos a la app (ChatSession.kt) ==="
Write-Output ("TRUST_ROOT_PUB_B64 = " + ($pub.ToString() -replace "^ROOT_PUB_B64 = ", ""))
Write-Output ("ONION_RELAY_URL    = ws://" + (Get-Content "$base\onion\hostname"))
