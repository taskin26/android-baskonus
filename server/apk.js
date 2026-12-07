/**
 * Davet sayfasından indirilen APK. En son sürüm GitHub'dan alınır, böylece yeni sürüm için
 * sunucuyu yeniden kurmak gerekmez. GitHub'a ulaşılamazsa sunucuyla gelen kopya verilir.
 */
const fs = require('node:fs/promises');
const path = require('node:path');

const URL = process.env.APK_URL ||
  'https://raw.githubusercontent.com/taskin26/android-baskonus/main/server/public/bas-konus.apk';
const CACHE_MS = 5 * 60 * 1000;

let cached = null;
let checkedAt = 0;
let pending = null;

async function refresh() {
  try {
    const res = await fetch(URL, { signal: AbortSignal.timeout(10000) });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const body = Buffer.from(await res.arrayBuffer());
    if (body.toString('latin1', 0, 2) !== 'PK') throw new Error('APK değil');
    cached = body;
  } catch (err) {
    console.warn('Son APK alınamadı:', err.message);
    cached ||= await fs.readFile(path.join(__dirname, 'public', 'bas-konus.apk'));
  }
  checkedAt = Date.now();
}

module.exports = async () => {
  if (!cached || Date.now() - checkedAt > CACHE_MS) {
    pending ||= refresh().finally(() => { pending = null; });
    await pending;
  }
  return cached;
};
