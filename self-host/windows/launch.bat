@echo off
set PORT=8801
call C:\fcyber-relay\trust.bat
start "" /b "C:\fcyber-relay\node\node.exe" "C:\fcyber-relay\relay\packages\server\src\main.ts"
start "" /b "C:\fcyber-relay\tor-bundle\tor\tor.exe" -f "C:\fcyber-relay\torrc"
