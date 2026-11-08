# chat-server staging deployment (PRODUCTION_PLAN.md A10). Node 24 (matches docs/PINS.md's pin,
# "node v24.22.2") has native TypeScript syntax stripping built in, so there is no build/compile
# step -- `node src/main.ts` runs the TS source directly, exactly as every local test already
# does (NodeServerProcess.kt, test/kit.ts both spawn `node <path>/main.ts`).
#
# NOT the -alpine variant: @chat/protocol depends on @signalapp/libsignal-client, whose prebuilt
# native binary needs glibc (ld-linux-x86-64.so.2) and is loaded eagerly on import, even though
# this server's own code never calls the hybrid-crypto functions that need it -- confirmed by a
# real local `docker run`: Alpine (musl) failed immediately with ERR_DLOPEN_FAILED, the Debian-
# based image below starts clean.
FROM node:24.22.2

WORKDIR /app
COPY package.json package-lock.json tsconfig.json ./
COPY packages ./packages

RUN npm ci --omit=dev

WORKDIR /app/packages/server
EXPOSE 8800
CMD ["node", "start.mjs"]
