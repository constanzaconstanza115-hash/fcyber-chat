# FCyber -- upgrade the server's SSH to a post-quantum key exchange (owner 2026-12-01).
#
# Windows 10's built-in OpenSSH 9.5 ships WITHOUT the PQ hybrids (no sntrup761 / mlkem768), so SSH
# sessions were "store now, decrypt later" exposed. This replaces it with Microsoft's official
# Win32-OpenSSH MSI (hash-pinned), then:
#   - KexAlgorithms: ONLY mlkem768x25519-sha256 / sntrup761x25519 (hybrid: PQ + classical)
#   - PasswordAuthentication no (keys only -- that's all we use)
#   - firewall: SSH reachable from the home LAN only
# Runs as SYSTEM from a one-shot scheduled task, because it restarts the very sshd you'd be using.
# If the new sshd does not come up, it rolls back to the built-in one and the old config.
#
#   schtasks /create /tn FCyberSshUpgrade /tr "powershell -NoProfile -ExecutionPolicy Bypass -File C:\fcyber-relay\ssh-pq-upgrade.ps1" /sc once /st 00:00 /ru SYSTEM /f
#   schtasks /run /tn FCyberSshUpgrade        (log: C:\fcyber-relay\ssh-pq-upgrade.log)

$ErrorActionPreference = "Continue"
$log = "C:\fcyber-relay\ssh-pq-upgrade.log"
function L($m) { "$(Get-Date -Format s)  $m" | Out-File -Append -Encoding utf8 $log }

$url  = "https://github.com/PowerShell/Win32-OpenSSH/releases/download/10.0.0.0p2-Preview/OpenSSH-Win64-v10.0.0.0.msi"
$sha  = "DDEC9C53864280759CF9F74791CEFD387100E3946AA849A1C138A4ED1B96B7D9"
$msi  = "C:\fcyber-relay\OpenSSH-Win64-v10.0.0.0.msi"
$cfg  = "C:\ProgramData\ssh\sshd_config"
$bak  = "C:\ProgramData\ssh\sshd_config.bak-fcyber"
$newSshd = "C:\Program Files\OpenSSH\sshd.exe"

L "=== start"
try {
  [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
  Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $msi
} catch { L "download failed: $_"; exit 1 }
$got = (Get-FileHash $msi -Algorithm SHA256).Hash
if ($got -ne $sha) { L "HASH MISMATCH $got -- aborting, nothing changed"; Remove-Item $msi -Force; exit 1 }
L "msi hash ok"

Copy-Item $cfg $bak -Force
L "config backed up"

function Rollback($why) {
  L "ROLLBACK: $why"
  Copy-Item $bak $cfg -Force
  Stop-Service sshd -Force -ErrorAction SilentlyContinue
  Start-Process msiexec.exe -ArgumentList "/x `"$msi`" /qn" -Wait
  Add-WindowsCapability -Online -Name OpenSSH.Server~~~~0.0.1.0 | Out-Null
  Set-Service sshd -StartupType Automatic -ErrorAction SilentlyContinue
  Start-Service sshd -ErrorAction SilentlyContinue
  L "rollback done, sshd: $((Get-Service sshd -ErrorAction SilentlyContinue).Status)"
  exit 1
}

# 1) remove the in-box server (keeps C:\ProgramData\ssh: host keys, authorized keys, config)
Stop-Service sshd -Force -ErrorAction SilentlyContinue
Remove-WindowsCapability -Online -Name OpenSSH.Server~~~~0.0.1.0 | Out-Null
L "in-box sshd removed"

# 2) install the official MSI (server + client)
$p = Start-Process msiexec.exe -ArgumentList "/i `"$msi`" /qn /norestart /l*v C:\fcyber-relay\ssh-msi.log" -Wait -PassThru
L "msiexec exit $($p.ExitCode)"
if (-not (Test-Path $newSshd)) { Rollback "new sshd.exe missing" }
Stop-Service sshd -Force -ErrorAction SilentlyContinue

# 3) harden the config: these lines go FIRST (first value wins in sshd_config)
$hard = @(
  "# FCyber 2026-12-01: post-quantum hybrid key exchange only, keys only",
  "KexAlgorithms mlkem768x25519-sha256,sntrup761x25519-sha512@openssh.com,sntrup761x25519-sha512",
  "PasswordAuthentication no",
  "KbdInteractiveAuthentication no",
  "PermitEmptyPasswords no",
  ""
)
$body = Get-Content $bak | Where-Object { $_ -notmatch '^\s*(KexAlgorithms|PasswordAuthentication|KbdInteractiveAuthentication|PermitEmptyPasswords)\b' }
Set-Content -Path $cfg -Value ($hard + $body) -Encoding ascii
$t = & $newSshd -t -f $cfg 2>&1
if ($LASTEXITCODE -ne 0) { L "config test failed: $t"; Rollback "bad config" }
L "config ok"

# 4) firewall: LAN only
Get-NetFirewallRule -Direction Inbound -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -match 'ssh' -and $_.Name -ne 'FCyber-SSH-LAN' } | Disable-NetFirewallRule
if (-not (Get-NetFirewallRule -Name FCyber-SSH-LAN -ErrorAction SilentlyContinue)) {
  New-NetFirewallRule -Name FCyber-SSH-LAN -DisplayName "FCyber SSH (LAN only)" -Direction Inbound -Protocol TCP -LocalPort 22 -RemoteAddress LocalSubnet -Action Allow -Profile Private | Out-Null
}
L "firewall: LAN only"

# 5) start and confirm
Set-Service sshd -StartupType Automatic
Start-Service sshd -ErrorAction SilentlyContinue
Start-Sleep 3
if ((Get-Service sshd -ErrorAction SilentlyContinue).Status -ne 'Running') { Rollback "sshd not running" }
$path = (Get-CimInstance Win32_Service -Filter "Name='sshd'").PathName
L "OK sshd running: $path"
Remove-Item $msi -Force -ErrorAction SilentlyContinue
L "=== done"
