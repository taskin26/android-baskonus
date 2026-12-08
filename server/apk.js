/**
 * Davet sayfasından indirilen APK ve sürüm bilgisi. En son sürüm GitHub'dan alınır, böylece yeni
 * sürüm için sunucuyu yeniden kurmak gerekmez. GitHub'a ulaşılamazsa sunucuyla gelen kopya verilir.
 * version.json: { versionCode, versionName, sha256 }
 */
const crypto = require('node:crypto');
const fs = require('node:fs/promises');
const path = require('node:path');

const BASE_URL = process.env.APK_BASE_URL ||
  'https://raw.githubusercontent.com/taskin26/android-baskonus/main/server/public';
const CACHE_MS = 5 * 60 * 1000;

let cached = null;
let checkedAt = 0;
let pending = null;

/** APK ile sürüm bilgisi birbirini tutmuyorsa (biri henüz güncellenmediyse) hata verir. */
async function load(read) {
  const version = JSON.parse((await read('version.json')).toString('utf8'));
  if (version.sha256 === cached?.version.sha256) return cached;
  const apk = await read('bas-konus.apk');
  if (crypto.createHash('sha256').update(apk).digest('hex') !== version.sha256) {
    throw new Error('APK ile sürüm bilgisi uyuşmuyor');
  }
  return { apk, version };
}

const fromDisk = (name) => fs.readFile(path.join(__dirname, 'public', name));

async function fromGitHub(name) {
  const res = await fetch(`${BASE_URL}/${name}`, { signal: AbortSignal.timeout(60000) });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return Buffer.from(await res.arrayBuffer());
}

async function refresh() {
  try {
    cached = await load(fromGitHub);
  } catch (err) {
    console.warn('Son APK alınamadı:', err.message);
    cached ||= await load(fromDisk);
  }
  checkedAt = Date.now();
}

// Render ücretsiz planda ayda 5 GB verir; yoğun günde indirmeler GitHub'a yönlendirilir
const DAILY_LIMIT_BYTES = 300 * 1024 * 1024;
let served = { day: '', bytes: 0 };

/** Bu indirme sunucudan verilebilir mi? Verilemezse yönlendirilecek adresi döner. */
function redirectFor(size) {
  const day = new Date().toISOString().slice(0, 10);
  if (served.day !== day) served = { day, bytes: 0 };
  if (served.bytes + size > DAILY_LIMIT_BYTES) return `${BASE_URL}/bas-konus.apk`;
  served.bytes += size;
  return null;
}

module.exports = async () => {
  if (!cached || Date.now() - checkedAt > CACHE_MS) {
    pending ||= refresh().finally(() => { pending = null; });
    await pending;
  }
  return cached;
};
module.exports.redirectFor = redirectFor;
