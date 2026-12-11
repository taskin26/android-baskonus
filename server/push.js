'use strict';
/**
 * Google Firebase (FCM) ile telefonu uyandırma. Telefonun sistemi uygulamayı arka planda öldürse bile
 * Google'ın bildirim servisi ulaşır; uygulama uyanıp sunucuya yeniden bağlanır.
 * FCM_SERVICE_ACCOUNT ortam değişkeni (Firebase hizmet hesabı JSON'u) yoksa hiçbir şey yapmaz.
 */
const crypto = require('crypto');
const db = require('./db');

const EVENT_GAP_MS = 15 * 1000; // Aynı kişiye üst üste uyandırma gitmesin
const KEEPALIVE_GAP_MS = 60 * 60 * 1000; // Çevrimdışı görünen telefon saatte bir uyandırılır

let account = null;
try {
  account = process.env.FCM_SERVICE_ACCOUNT ? JSON.parse(process.env.FCM_SERVICE_ACCOUNT) : null;
  if (account && !(account.client_email && account.private_key && account.project_id)) throw new Error('eksik alan');
} catch (err) {
  console.warn('FCM_SERVICE_ACCOUNT okunamadı, uyandırma kapalı:', err.message);
  account = null;
}
const fcmBase = (process.env.FCM_BASE_URL || 'https://fcm.googleapis.com').replace(/\/$/, '');

const tokens = new Map(); // kullanıcı id -> FCM jetonu
const lastWake = new Map(); // kullanıcı id -> zaman
let access = null;

const enabled = () => account !== null;

async function load() {
  if (!enabled()) return;
  console.log(`Telefon uyandırma açık (Firebase projesi: ${account.project_id})`);
  for (const row of await db.rows('SELECT id, push_token FROM users WHERE push_token IS NOT NULL')) {
    tokens.set(row.id, row.push_token);
  }
}

async function setToken(userId, token) {
  // Aynı telefona başka hesapla girildiyse eski hesap o telefonu uyandırmasın
  const others = await db.rows('UPDATE users SET push_token = NULL WHERE push_token = $1 AND id <> $2 RETURNING id',
    [token, userId]);
  for (const { id } of others) tokens.delete(id);
  await db.rows('UPDATE users SET push_token = $1 WHERE id = $2', [token, userId]);
  if (token) tokens.set(userId, token);
  else tokens.delete(userId);
}

const canWake = (userId) => enabled() && tokens.has(userId);

async function accessToken() {
  if (access && access.expires > Date.now() + 60 * 1000) return access.token;
  const now = Math.floor(Date.now() / 1000);
  const audience = account.token_uri || 'https://oauth2.googleapis.com/token';
  const part = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
  const unsigned = `${part({ alg: 'RS256', typ: 'JWT' })}.${part({
    iss: account.client_email,
    scope: 'https://www.googleapis.com/auth/firebase.messaging',
    aud: audience,
    iat: now,
    exp: now + 3600
  })}`;
  const signature = crypto.sign('RSA-SHA256', Buffer.from(unsigned), account.private_key).toString('base64url');
  const res = await fetch(audience, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
      assertion: `${unsigned}.${signature}`
    })
  });
  if (!res.ok) throw new Error(`Google girişi başarısız: ${res.status}`);
  const body = await res.json();
  access = { token: body.access_token, expires: Date.now() + (body.expires_in || 3600) * 1000 };
  return access.token;
}

async function send(userId, reason) {
  const token = tokens.get(userId);
  if (!token) return;
  const res = await fetch(`${fcmBase}/v1/projects/${account.project_id}/messages:send`, {
    method: 'POST',
    headers: { authorization: `Bearer ${await accessToken()}`, 'content-type': 'application/json' },
    body: JSON.stringify({
      message: { token, data: { type: 'wake', reason }, android: { priority: 'HIGH', ttl: '120s' } }
    })
  });
  if (res.status === 404 || res.status === 400) {
    // Uygulama silinmiş ya da jeton eskimiş
    if (tokens.get(userId) === token) {
      tokens.delete(userId);
      await db.rows('UPDATE users SET push_token = NULL WHERE id = $1 AND push_token = $2', [userId, token]);
    }
    return;
  }
  if (!res.ok) throw new Error(`FCM ${res.status}`);
}

/** Verilen kişilerin telefonlarını uyandırır; bağlı olanları çağıran ayıklamalıdır. */
function wake(userIds, reason, gap = EVENT_GAP_MS) {
  if (!enabled()) return;
  const now = Date.now();
  for (const id of userIds) {
    if (!tokens.has(id) || now - (lastWake.get(id) || 0) < gap) continue;
    lastWake.set(id, now);
    send(id, reason).catch((err) => console.warn('Uyandırılamadı:', err.message));
  }
}

/** Çevrimdışı görünen ama son bir haftada bağlanmış telefonları arada bir uyandırır. */
async function keepAlive(isOnline) {
  if (!enabled()) return;
  const recent = await db.rows(`SELECT id FROM users WHERE push_token IS NOT NULL
    AND last_seen > now() - interval '7 days'`);
  wake(recent.map((r) => r.id).filter((id) => !isOnline(id)), 'keepalive', KEEPALIVE_GAP_MS);
}

module.exports = { enabled, load, setToken, canWake, wake, keepAlive };
