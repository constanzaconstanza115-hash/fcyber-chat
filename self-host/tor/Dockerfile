# Minimal Tor image for our onion service. We ship our own torrc so there are no third-party
# defaults -- this runs ONLY the hidden service, no SOCKS proxy, no relaying for anyone else.
FROM debian:bookworm-slim

RUN apt-get update \
 && apt-get install -y --no-install-recommends tor \
 && rm -rf /var/lib/apt/lists/*

COPY torrc /etc/tor/torrc
COPY entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh

# Starts as root only to fix the volume's ownership, then drops to the unprivileged debian-tor user
# before launching tor (see entrypoint.sh). Tor refuses to use a HiddenServiceDir that is not owned
# by its own user and mode 0700, which is exactly what the entrypoint guarantees.
ENTRYPOINT ["/entrypoint.sh"]
