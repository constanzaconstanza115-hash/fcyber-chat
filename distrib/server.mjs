// Minimal static file server for distributing test APKs via a stable link (same pattern as
// PhoneGuard/the game: Railway-hosted, content replaced on each release, link never changes).
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const PUBLIC_DIR = path.join(HERE, 'public');
const PORT = process.env.PORT || 8080;

const server = http.createServer((req, res) => {
  const reqPath = decodeURIComponent(req.url.split('?')[0]);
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
  fs.createReadStream(filePath).pipe(res);
});

server.listen(PORT, () => {});
