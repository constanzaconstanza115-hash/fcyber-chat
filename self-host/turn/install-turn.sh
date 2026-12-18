#!/usr/bin/env bash
# FCyber -- self-hosted TURN relay for voice calls (owner decision 2026-12-01: VPS for now).
#
# Why: calls are WebRTC; without a relay the two phones connect directly and each sees the other's
# IP. Every call is forced through this relay (the app uses iceTransportPolicy=RELAY), so peers only
# ever see this server. The relay forwards already end-to-end encrypted audio (FrameCryptor, key
# from the post-quantum 1:1 channel) -- it cannot hear the call. It does see both callers' IPs while
# a call runs; it keeps nothing (no logs, nothing on disk).
#
# Credentials are NOT baked into the app: coturn runs with `use-auth-secret` (TURN REST API). The
# relay server (behind Tor) holds the same secret and hands each authenticated user a short-lived
# username/password. Leak one and it stops working within hours.
#
# Run once as root on a fresh Ubuntu 24.04 VPS:   bash install-turn.sh
# It prints the shared secret ONCE at the end -- it goes to the relay server as TURN_SECRET.
set -euo pipefail

[ "$(id -u)" = 0 ] || { echo "run as root"; exit 1; }
export DEBIAN_FRONTEND=noninteractive

apt-get update -q
apt-get -y -q upgrade
apt-get -y -q install coturn ufw openssl unattended-upgrades
dpkg-reconfigure -f noninteractive unattended-upgrades

PUBIP=$(curl -4 -s https://api.ipify.org || true)
[ -n "$PUBIP" ] || PUBIP=$(hostname -I | awk '{print $1}')

SECRET_FILE=/etc/turnserver-secret
if [ ! -s "$SECRET_FILE" ]; then
  umask 077; openssl rand -hex 32 > "$SECRET_FILE"
fi
SECRET=$(cat "$SECRET_FILE")

# TLS for turns:443 (passes networks that block UDP/odd ports). Self-signed is fine: the media is
# end-to-end encrypted independently of this TLS; it only makes the traffic look like HTTPS.
mkdir -p /etc/coturn
if [ ! -s /etc/coturn/cert.pem ]; then
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 3650 \
    -subj "/CN=$PUBIP" -keyout /etc/coturn/key.pem -out /etc/coturn/cert.pem 2>/dev/null
fi
chown -R turnserver:turnserver /etc/coturn; chmod 600 /etc/coturn/key.pem

cat > /etc/turnserver.conf <<EOF
# FCyber TURN -- relay only, no logs, short-lived credentials only
listening-port=3478
tls-listening-port=443
external-ip=$PUBIP
min-port=49160
max-port=49400
realm=fcyber
use-auth-secret
static-auth-secret=$SECRET
cert=/etc/coturn/cert.pem
pkey=/etc/coturn/key.pem
no-tlsv1
no-tlsv1_1
fingerprint
no-cli
no-multicast-peers
no-loopback-peers
# never a door into private networks
denied-peer-ip=0.0.0.0-0.255.255.255
denied-peer-ip=10.0.0.0-10.255.255.255
denied-peer-ip=100.64.0.0-100.127.255.255
denied-peer-ip=127.0.0.0-127.255.255.255
denied-peer-ip=169.254.0.0-169.254.255.255
denied-peer-ip=172.16.0.0-172.31.255.255
denied-peer-ip=192.168.0.0-192.168.255.255
# NOT denied: \$PUBIP itself -- with relay-only ICE both phones' relay addresses ARE this server's
# IP, so denying it breaks every call (found 2026-12-01: calls dropped on answer).
denied-peer-ip=::1
denied-peer-ip=fc00::-fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff
denied-peer-ip=fe80::-febf:ffff:ffff:ffff:ffff:ffff:ffff:ffff
# cap bandwidth per session; sessions per user: a group call (8 people, mesh) needs up to 7 links x 3 transports = 21 (owner 2026-12-03: 4 left group calls stuck "conectando")
max-bps=256000
user-quota=30
total-quota=200
stale-nonce=600
# audit 2026-12-17: the app never uses TCP relay allocations (RFC 6062); without them TURN cannot be
# used as a TCP proxy to arbitrary hosts
no-tcp-relay
# no logs at all
log-file=/dev/null
no-stdout-log
EOF
chmod 640 /etc/turnserver.conf; chown root:turnserver /etc/turnserver.conf
sed -i 's/^#\?TURNSERVER_ENABLED=.*/TURNSERVER_ENABLED=1/' /etc/default/coturn 2>/dev/null || true

# port 443 needs the bind capability for the unprivileged turnserver user
mkdir -p /etc/systemd/system/coturn.service.d
cat > /etc/systemd/system/coturn.service.d/fcyber.conf <<'EOF'
[Service]
AmbientCapabilities=CAP_NET_BIND_SERVICE
EOF

# the system journal too: RAM only, nothing kept across reboots
mkdir -p /etc/systemd/journald.conf.d
printf '[Journal]\nStorage=volatile\nRuntimeMaxUse=16M\n' > /etc/systemd/journald.conf.d/fcyber.conf
rm -rf /var/log/journal

# SSH: keys only, post-quantum hybrid key exchange only (whatever this OpenSSH supports)
KEX=$(ssh -Q kex | grep -E '^(mlkem768x25519-sha256|sntrup761x25519-sha512(@openssh.com)?)$' | paste -sd, -)
[ -n "$KEX" ] || { echo "this OpenSSH has no PQ kex -- refusing to continue"; exit 1; }
cat > /etc/ssh/sshd_config.d/00-fcyber.conf <<EOF
KexAlgorithms $KEX
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin prohibit-password
EOF
sshd -t

ufw --force reset >/dev/null
ufw default deny incoming
ufw default allow outgoing
ufw limit 22/tcp
ufw allow 3478/udp
ufw allow 3478/tcp
ufw allow 443/tcp
ufw allow 49160:49400/udp
ufw --force enable

systemctl daemon-reload
systemctl restart systemd-journald ssh
systemctl enable coturn
systemctl restart coturn
sleep 2
systemctl is-active coturn

echo "TURN listo en $PUBIP (3478 udp/tcp, 443 tls). SSH kex: $KEX"
echo "TURN_SECRET (va SOLO al relay, nunca a la app ni a un chat):"
cat "$SECRET_FILE"
