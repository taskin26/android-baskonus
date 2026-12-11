const http = require('node:http');
const db = require('./db');
const api = require('./api');
const realtime = require('./realtime');
const push = require('./push');
const { invitePage, resetPage } = require('./pages');
const latestApk = require('./apk');

const PORT = process.env.PORT || 8080;
const MAX_BODY_BYTES = 128 * 1024; // Profil resmi sığsın

for (const name of ['DATABASE_URL', 'INVITE_CODE']) {
  if (!process.env[name]?.trim()) {
    console.error(`${name} ayarı eksik`);
    process.exit(1);
  }
}
process.env.INVITE_CODE = process.env.INVITE_CODE.trim();

async function readJson(req) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) throw new api.ApiError(413, 'İstek çok büyük');
    chunks.push(chunk);
  }
  try {
    const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
    if (body && typeof body === 'object') return body;
  } catch { /* aşağıda hata döner */ }
  throw new api.ApiError(400, 'Geçersiz istek');
}

function reply(res, status, body) {
  const binary = Buffer.isBuffer(body);
  res.writeHead(status, {
    'Content-Type': binary ? 'application/octet-stream' : 'application/json; charset=utf-8',
    'Cache-Control': 'no-store'
  });
  res.end(binary ? body : JSON.stringify(body || {}));
}

const server = http.createServer(async (req, res) => {
  try {
    const link = /^\/(davet|sifre)\/([A-Za-z0-9-]{1,64})(?:\?.*)?$/.exec(req.url);
    const match = /^\/api\/([a-z_]+)$/.exec(req.url);
    if (req.method === 'POST' && match) {
      const token = /^Bearer (.+)$/.exec(req.headers.authorization || '')?.[1];
      reply(res, 200, await api.call(match[1], token, await readJson(req)));
    } else if (link) {
      const [, kind, code] = link;
      const valid = kind === 'sifre' || await api.isValidInvite(code);
      res.writeHead(valid ? 200 : 404, {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
        'Referrer-Policy': 'no-referrer',
        'X-Robots-Tag': 'noindex'
      });
      res.end(kind === 'sifre' ? resetPage(code) : invitePage(valid ? code : null));
    } else if (req.url === '/bas-konus.apk') {
      const { apk, version } = await latestApk();
      const elsewhere = latestApk.redirectFor(apk.length);
      if (elsewhere) {
        res.writeHead(302, { Location: elsewhere });
        res.end();
        return;
      }
      res.writeHead(200, {
        'Content-Type': 'application/vnd.android.package-archive',
        'Content-Disposition': `attachment; filename="Bas-Konus-${version.versionName}.apk"`,
        'Content-Length': apk.length,
        'Cache-Control': 'no-cache'
      });
      res.end(apk);
    } else if (req.url === '/surum') {
      const { versionCode, versionName } = (await latestApk()).version;
      reply(res, 200, { versionCode, versionName });
    } else if (req.url === '/') {
      res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('Bas Konuş sunucusu çalışıyor\n');
    } else {
      reply(res, 404, { error: 'Bulunamadı' });
    }
  } catch (err) {
    if (!(err instanceof api.ApiError)) console.error(req.url, err);
    if (!res.headersSent) {
      reply(res, err.status || 500, { error: err.status ? err.message : 'Sunucu hatası, tekrar dene' });
    }
  }
});

async function main() {
  await db.init();
  await db.cleanup();
  await push.load();
  setInterval(() => db.cleanup().catch((err) => console.warn('Temizlik hatası:', err.message)),
    6 * 60 * 60 * 1000);
  const detach = realtime.attach(server, api);
  server.listen(PORT, () => console.log(`Bas Konuş sunucusu ${PORT} portunda`));
  process.on('SIGTERM', () => {
    detach();
    server.close(() => process.exit(0));
    setTimeout(() => process.exit(0), 3000).unref();
  });
}

main().catch((err) => {
  console.error('Başlatılamadı:', err.message);
  process.exit(1);
});
