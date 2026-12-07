const crypto = require('node:crypto');
const { promisify } = require('node:util');

const scrypt = promisify(crypto.scrypt);

async function hashPassword(password) {
  const salt = crypto.randomBytes(16);
  return `${salt.toString('hex')}:${(await scrypt(password, salt, 32)).toString('hex')}`;
}

async function checkPassword(password, stored) {
  const [salt, hash] = stored.split(':').map((part) => Buffer.from(part, 'hex'));
  return crypto.timingSafeEqual(await scrypt(password, salt, 32), hash);
}

const newToken = () => crypto.randomBytes(32).toString('base64url');
const INVITE_CHARS = 'abcdefghjkmnpqrstuvwxyz23456789';
const newInviteCode = () =>
  Array.from({ length: 14 }, () => INVITE_CHARS[crypto.randomInt(INVITE_CHARS.length)]).join('');
const sha256 = (text) => crypto.createHash('sha256').update(text).digest('hex');
const safeEqual = (a, b) => crypto.timingSafeEqual(Buffer.from(sha256(a)), Buffer.from(sha256(b)));

/** 0532..., 532..., 90532..., 0090532... ve +90532... biçimlerini +90532... yapar. Geçersizse null. */
function normalizePhone(input) {
  const text = String(input || '').trim();
  let digits = text.replace(/\D/g, '');
  if (!text.startsWith('+')) {
    if (digits.startsWith('00')) digits = digits.slice(2);
    else if (/^0\d{10}$/.test(digits)) digits = `90${digits.slice(1)}`;
    else if (/^5\d{9}$/.test(digits)) digits = `90${digits}`;
  }
  return /^[1-9]\d{7,14}$/.test(digits) ? `+${digits}` : null;
}

/** Bellekte tutulan basit deneme sınırı. */
class Limiter {
  constructor(max, windowMs) {
    this.max = max;
    this.windowMs = windowMs;
    this.hits = new Map();
    setInterval(() => {
      for (const [key, hit] of this.hits) if (hit.until < Date.now()) this.hits.delete(key);
    }, windowMs).unref();
  }

  blocked(key) {
    const hit = this.hits.get(key);
    return Boolean(hit && hit.until > Date.now() && hit.count >= this.max);
  }

  add(key) {
    const hit = this.hits.get(key);
    if (hit && hit.until > Date.now()) hit.count++;
    else this.hits.set(key, { count: 1, until: Date.now() + this.windowMs });
  }
}

module.exports = { hashPassword, checkPassword, newToken, newInviteCode, sha256, safeEqual, normalizePhone, Limiter };
