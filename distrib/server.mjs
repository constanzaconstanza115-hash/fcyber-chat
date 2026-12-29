// Minimal static file server for distributing test APKs via a stable link (same pattern as
// PhoneGuard/the game: Railway-hosted, content replaced on each release, link never changes).
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const PUBLIC_DIR = path.join(HERE, 'public');
const PORT = process.env.PORT || 8080;

// Owner decision 2026-11-09, after a femscanner self-scan of this domain: this page has no forms,
// no scripts, no third-party content -- a strict CSP costs nothing real here and closes the
// "missing security header" findings (HSTS/CSP/X-Frame-Options/X-Content-Type-Options) the scan
// reported. Applied to every response, not just the HTML one, so a 404 or the APK download gets
// the same baseline.
const SECURITY_HEADERS = {
  'Strict-Transport-Security': 'max-age=63072000; includeSubDomains',
  'Content-Security-Policy': "default-src 'none'",
  'X-Frame-Options': 'DENY',
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'no-referrer',
};

// Owner 2026-12-27: no downloads from North Korea (US sanctions; the one country with no general
// license found for communications software -- see the legal notes). Its whole official IPv4
// allocation is APNIC's 175.45.176.0/22 (Star JV, AS131279). The address is only compared here,
// in memory, never stored or logged. Anyone can still get around it with a VPN or Tor; this is the
// reasonable, good-faith measure, not a guarantee.
function clientIp(req) {
  const real = req.headers['x-real-ip'];
  const fwd = req.headers['x-forwarded-for'];
  const ip = (typeof real === 'string' && real) || (typeof fwd === 'string' && fwd.split(',').pop().trim()) || req.socket.remoteAddress || '';
  return ip.replace(/^::ffff:/, '');
}

export function isBlockedRegion(ip) {
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip);
  if (!m) return false;
  const [a, b, c] = [Number(m[1]), Number(m[2]), Number(m[3])];
  return a === 175 && b === 45 && c >= 176 && c <= 179; // 175.45.176.0/22
}

const BLOCKED_BODY = 'This download is not available in your region (US sanctions).\n' +
  'Esta descarga no está disponible en tu región (sanciones de EE. UU.).\n';

const server = http.createServer((req, res) => {
  try {
    handle(req, res);
  } catch {
    // Audit 26: whatever goes wrong with one request, the server keeps running.
    try { if (!res.headersSent) res.writeHead(500); res.end(); } catch { /* socket already gone */ }
  }
});

function handle(req, res) {
  for (const [k, v] of Object.entries(SECURITY_HEADERS)) res.setHeader(k, v);
  if (isBlockedRegion(clientIp(req))) {
    res.writeHead(451, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end(BLOCKED_BODY);
    return;
  }
  // Audit 26 (2026-12-28): a malformed escape ("/%E0%A4%A") made decodeURIComponent throw inside
  // this handler, which crashed the whole process: one request took downloads and updates offline.
  let reqPath;
  try {
    reqPath = decodeURIComponent((req.url || '/').split('?')[0]);
  } catch {
    res.writeHead(400);
    res.end('bad request');
    return;
  }
  if (reqPath.includes('\0')) { res.writeHead(400); res.end('bad request'); return; }

  // Owner 2026-11-28: Android App Links verification. The OS fetches this to confirm the app owns
  // the domain, so a tapped invite link opens the app instead of the browser. Must be real JSON
  // (not an octet-stream attachment like the APK), so it is special-cased here.
  if (reqPath === '/.well-known/assetlinks.json') {
    try {
      const body = fs.readFileSync(path.join(PUBLIC_DIR, '.well-known', 'assetlinks.json'));
      res.writeHead(200, { 'Content-Type': 'application/json', 'Content-Length': body.length });
      res.end(body);
    } catch {
      res.writeHead(404);
      res.end('not found');
    }
    return;
  }

  // Owner 2026-11-29: security.txt (RFC 9116) so anyone who finds a vulnerability knows where to
  // report it. Canonical location is /.well-known/security.txt; /security.txt is served too as a
  // convenience redirect-free alias. Served as text/plain (not an octet-stream attachment), so the
  // generic file handler below (which forces a download) must not catch it first.
  if (reqPath === '/.well-known/security.txt' || reqPath === '/security.txt') {
    try {
      const body = fs.readFileSync(path.join(PUBLIC_DIR, '.well-known', 'security.txt'));
      res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8', 'Content-Length': body.length });
      res.end(body);
    } catch {
      res.writeHead(404);
      res.end('not found');
    }
    return;
  }

  // The invite-link landing page (shown only when the app is NOT installed; when it is, App Links
  // opens the app and this page is never seen). Served as real HTML, not a download. The CHAT1
  // token travels in the URL fragment, which the browser never sends here, so this server never
  // sees it. Inline styles are allowed; no scripts at all.
  if (reqPath === '/add' || reqPath === '/add/') {
    try {
      const body = fs.readFileSync(path.join(PUBLIC_DIR, 'add.html'));
      res.setHeader('Content-Security-Policy', "default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:");
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Length': body.length });
      res.end(body);
    } catch {
      res.writeHead(404);
      res.end('not found');
    }
    return;
  }

  if (reqPath === '/' || reqPath === '') {
    const files = fs.readdirSync(PUBLIC_DIR).filter((f) => !f.startsWith('.'));
    const links = files.map((f) => `<li><a href="/${encodeURIComponent(f)}">${f}</a></li>`).join('');
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    res.end(`<!doctype html><html><body><h3>FCyber Chat -- test builds</h3><ul>${links}</ul></body></html>`);
    return;
  }
  const filePath = path.join(PUBLIC_DIR, path.normalize(reqPath).replace(/^\/+/, ''));
  if (!filePath.startsWith(PUBLIC_DIR) || !fs.existsSync(filePath) || !fs.statSync(filePath).isFile()) {
    res.writeHead(404);
    res.end('not found');
    return;
  }
  const contentType = filePath.endsWith('.apk') ? 'application/vnd.android.package-archive' : 'application/octet-stream';
  res.writeHead(200, {
    'Content-Type': contentType,
    'Content-Length': fs.statSync(filePath).size,
    'Content-Disposition': `attachment; filename="${path.basename(filePath)}"`,
  });
  // Audit 26: a read error must not become an unhandled 'error' event (that also crashes the process).
  fs.createReadStream(filePath).on('error', () => res.destroy()).pipe(res);
}

server.listen(PORT, () => {});
