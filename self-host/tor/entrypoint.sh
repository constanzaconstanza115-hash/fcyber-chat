#!/bin/sh
# Fix the onion volume's ownership/permissions (Docker mounts named volumes as root), then drop to
# the unprivileged debian-tor user to run tor. Tor refuses a HiddenServiceDir that is not owned by
# its own user and mode 0700, so this guarantees exactly that before launching.
set -e

mkdir -p /var/lib/tor/onion/relay
chown -R debian-tor:debian-tor /var/lib/tor/onion
chmod 700 /var/lib/tor/onion/relay

exec su -s /bin/sh debian-tor -c "exec tor -f /etc/tor/torrc"
