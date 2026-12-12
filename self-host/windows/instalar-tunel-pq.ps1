# Post-quantum transport for the relay (owner 2026-12-11) -- NOT RUN YET. Run on the Dell, as Administrator.
#
# What it does (each step has a backup, nothing is deleted):
#   1. copies the relay code that has createTlsWsServer (server.ts + main.ts) from -Source, backing up the old ones to relay-bak-pq\
#   2. installs the TLS key + certificate (made on the owner's PC, never committed) into C:\fcyber-relay\tls, readable only by SYSTEM/Administrators
#   3. adds TLS_PORT / TLS_KEY_FILE / TLS_CERT_FILE to launch.bat (backup launch.bat.bak-pq)
#   4. adds `HiddenServicePort 8443 127.0.0.1:8802` to torrc after checking it with `tor --verify-config` (backup torrc.bak-pq)
# It does NOT restart anything. Restart the relay + tor yourself when ready (the old plain port 80 keeps working the whole time;
# phones that cannot use the PQ port simply keep using port 80).
#
# Usage:  powershell -ExecutionPolicy Bypass -File instalar-tunel-pq.ps1 -Source C:\path\to\Chat -TlsDir C:\path\to\release-signing\relay-tls
param(
  [Parameter(Mandatory = $true)][string]$Source,   # the Chat repo checkout (has packages\server\src\server.ts and main.ts)
  [Parameter(Mandatory = $true)][string]$TlsDir    # folder holding key.pem and cert.pem
)
$ErrorActionPreference = "Stop"
$base = "C:\fcyber-relay"
$srcDst = "$base\relay\packages\server\src"
$tor = "$base\tor-bundle\tor\tor.exe"
foreach ($f in @("$Source\packages\server\src\server.ts", "$Source\packages\server\src\main.ts", "$TlsDir\key.pem", "$TlsDir\cert.pem", $srcDst, $tor)) {
  if (-not (Test-Path $f)) { throw "missing: $f" }
}

# 1. relay code (with backup)
$bak = "$base\relay-bak-pq"
New-Item -ItemType Directory -Force $bak | Out-Null
foreach ($n in @("server.ts", "main.ts")) {
  if (-not (Test-Path "$bak\$n")) { Copy-Item "$srcDst\$n" "$bak\$n" }
  Copy-Item "$Source\packages\server\src\$n" "$srcDst\$n" -Force
}
Write-Host "1/4 relay code updated (old copies in $bak)"

# 2. TLS key + cert, only SYSTEM and Administrators
$tls = "$base\tls"
New-Item -ItemType Directory -Force $tls | Out-Null
Copy-Item "$TlsDir\key.pem" "$tls\key.pem" -Force
Copy-Item "$TlsDir\cert.pem" "$tls\cert.pem" -Force
icacls $tls /inheritance:r /grant:r "SYSTEM:(OI)(CI)F" "Administrators:(OI)(CI)F" | Out-Null
Write-Host "2/4 TLS key and cert installed in $tls (private to SYSTEM/Administrators)"

# 3. launch.bat environment
$lb = "$base\launch.bat"
if (-not (Test-Path "$lb.bak-pq")) { Copy-Item $lb "$lb.bak-pq" }
$lines = Get-Content $lb
if (-not (($lines -join "`n") -match 'TLS_PORT')) {
  $out = @()
  foreach ($l in $lines) {
    $out += $l
    if ($l -match '^\s*set PORT=') { $out += "set TLS_PORT=8802"; $out += "set TLS_KEY_FILE=$tls\key.pem"; $out += "set TLS_CERT_FILE=$tls\cert.pem" }
  }
  Set-Content $lb $out -Encoding ascii
}
Write-Host "3/4 launch.bat has the TLS_* variables"

# 4. torrc: one more virtual port on the same onion
$tr = "$base\torrc"
if (-not (Test-Path "$tr.bak-pq")) { Copy-Item $tr "$tr.bak-pq" }
$t = Get-Content $tr
if (-not (($t -join "`n") -match 'HiddenServicePort 8443')) {
  $new = @()
  foreach ($l in $t) { $new += $l; if ($l -match '^\s*HiddenServicePort 80 ') { $new += "HiddenServicePort 8443 127.0.0.1:8802" } }
  $cand = "$base\torrc.candidate"
  Set-Content $cand $new -Encoding ascii
  $ErrorActionPreference = "Continue"
  & $tor --verify-config -f $cand *> $null
  $ok = ($LASTEXITCODE -eq 0)
  $ErrorActionPreference = "Stop"
  Remove-Item $cand -Force
  if (-not $ok) { throw "tor rejected the new torrc; nothing changed in torrc" }
  Set-Content $tr $new -Encoding ascii
}
Write-Host "4/4 torrc has HiddenServicePort 8443 -> 127.0.0.1:8802"
Write-Host "DONE. Now restart the relay and tor (the plain port 80 is unchanged). Check with the phone app once the signed manifest says pq_tunnel."
