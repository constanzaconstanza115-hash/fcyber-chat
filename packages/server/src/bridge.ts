// TCP pass-through (PRODUCTION_PLAN.md A10). `main.ts` deliberately binds only 127.0.0.1 and
// never changes for a deployment (enforced by a static scan, no-logs.test.ts) -- Railway's edge
// only reaches a container that listens on all interfaces, so this is the one process allowed to
// bind the public port. It forwards raw bytes to the real relay on loopback and never inspects,
// logs, or stores anything about a connection, not even that one happened -- same "no logs" spirit
// as the relay itself, just enforced by having nothing in this file capable of logging at all.
import net from 'node:net';

const publicPort = Number(process.env.PORT ?? '8800');
const internalPort = Number(process.env.INTERNAL_PORT ?? '8801');
const internalHost = '127.0.0.1';

const server = net.createServer((client) => {
  const upstream = net.connect({ host: internalHost, port: internalPort });
  const cleanup = () => {
    client.destroy();
    upstream.destroy();
  };
  client.pipe(upstream);
  upstream.pipe(client);
  client.on('error', cleanup);
  upstream.on('error', cleanup);
  client.on('close', () => upstream.destroy());
  upstream.on('close', () => client.destroy());
});

server.listen(publicPort, '0.0.0.0');
