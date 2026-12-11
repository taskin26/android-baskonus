const { Pool } = require('pg');

const pool = new Pool({ connectionString: process.env.DATABASE_URL, max: 8 });
// Boştaki bağlantı koparsa (Neon uyuyunca olur) süreç çökmesin
pool.on('error', (err) => console.warn('Veritabanı bağlantısı koptu:', err.message));

const SCHEMA = `
CREATE TABLE IF NOT EXISTS users (
  id SERIAL PRIMARY KEY,
  phone TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL,
  password TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'available',
  token_hash TEXT UNIQUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE users ADD COLUMN IF NOT EXISTS email TEXT;
ALTER TABLE users ADD COLUMN IF NOT EXISTS emoji TEXT;
-- En son ne zaman bağlıydı ve telefonun durumu (sürüm, pil kısıtı); bağlantı sorunlarını bulmak için
ALTER TABLE users ADD COLUMN IF NOT EXISTS last_seen TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN IF NOT EXISTS device TEXT;
-- Profil resmi (küçük JPEG); photo_v her değişince artar, telefon önbelleği yenilensin
ALTER TABLE users ADD COLUMN IF NOT EXISTS photo BYTEA;
ALTER TABLE users ADD COLUMN IF NOT EXISTS photo_v INT NOT NULL DEFAULT 0;
-- Doğum günü yalnızca ay ve gün: "04-23"
ALTER TABLE users ADD COLUMN IF NOT EXISTS birthday TEXT;
-- Google bildirim servisi (FCM) jetonu; uygulama öldürülse de telefonu uyandırmak için
ALTER TABLE users ADD COLUMN IF NOT EXISTS push_token TEXT;
-- status: accepted | outgoing (istek gönderdim) | incoming (bana istek geldi) | blocked
CREATE TABLE IF NOT EXISTS contacts (
  user_id INT NOT NULL REFERENCES users ON DELETE CASCADE,
  peer_id INT NOT NULL REFERENCES users ON DELETE CASCADE,
  status TEXT NOT NULL,
  PRIMARY KEY (user_id, peer_id)
);
CREATE INDEX IF NOT EXISTS contacts_peer ON contacts (peer_id);
-- Kişiye benim verdiğim ad ("Annem"); yalnızca bana görünür
ALTER TABLE contacts ADD COLUMN IF NOT EXISTS nickname TEXT;
CREATE TABLE IF NOT EXISTS invites (
  code TEXT PRIMARY KEY,
  user_id INT NOT NULL REFERENCES users ON DELETE CASCADE,
  expires_at TIMESTAMPTZ NOT NULL DEFAULT now() + interval '7 days'
);
CREATE INDEX IF NOT EXISTS invites_user ON invites (user_id);
-- code_hash boşsa yönetici bağlantıyı henüz göndermemiştir
CREATE TABLE IF NOT EXISTS password_resets (
  user_id INT PRIMARY KEY REFERENCES users ON DELETE CASCADE,
  code_hash TEXT UNIQUE,
  expires_at TIMESTAMPTZ NOT NULL
);
CREATE TABLE IF NOT EXISTS groups (
  id SERIAL PRIMARY KEY,
  name TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS group_members (
  group_id INT NOT NULL REFERENCES groups ON DELETE CASCADE,
  user_id INT NOT NULL REFERENCES users ON DELETE CASCADE,
  PRIMARY KEY (group_id, user_id)
);
CREATE INDEX IF NOT EXISTS group_members_user ON group_members (user_id);
CREATE TABLE IF NOT EXISTS messages (
  id SERIAL PRIMARY KEY,
  sender_id INT NOT NULL REFERENCES users ON DELETE CASCADE,
  group_id INT REFERENCES groups ON DELETE CASCADE,
  audio BYTEA NOT NULL,
  duration_ms INT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- Emoji iletilerinde ses boştur
ALTER TABLE messages ADD COLUMN IF NOT EXISTS emoji TEXT;
-- Haftanın gevezesi: week, İstanbul saatine göre pazartesi günü
CREATE TABLE IF NOT EXISTS talk_stats (
  group_id INT NOT NULL REFERENCES groups ON DELETE CASCADE,
  user_id INT NOT NULL REFERENCES users ON DELETE CASCADE,
  week DATE NOT NULL,
  ms INT NOT NULL,
  PRIMARY KEY (group_id, week, user_id)
);
CREATE INDEX IF NOT EXISTS messages_sender ON messages (sender_id);
CREATE TABLE IF NOT EXISTS message_recipients (
  message_id INT NOT NULL REFERENCES messages ON DELETE CASCADE,
  user_id INT NOT NULL REFERENCES users ON DELETE CASCADE,
  heard BOOLEAN NOT NULL DEFAULT false,
  PRIMARY KEY (message_id, user_id)
);
CREATE INDEX IF NOT EXISTS message_recipients_user ON message_recipients (user_id);
-- live: canlı duyuldu, yalnızca 24 saatlik geçmişte görünür; Kaçırılan listesine girmez
ALTER TABLE message_recipients ADD COLUMN IF NOT EXISTS live BOOLEAN NOT NULL DEFAULT false;
-- Konum iletisi
ALTER TABLE messages ADD COLUMN IF NOT EXISTS lat DOUBLE PRECISION;
ALTER TABLE messages ADD COLUMN IF NOT EXISTS lon DOUBLE PRECISION;
CREATE INDEX IF NOT EXISTS messages_group ON messages (group_id, created_at);
`;

async function rows(sql, params) {
  return (await pool.query(sql, params)).rows;
}

async function transaction(fn) {
  const client = await pool.connect();
  try {
    await client.query('BEGIN');
    const result = await fn(async (sql, params) => (await client.query(sql, params)).rows);
    await client.query('COMMIT');
    return result;
  } catch (err) {
    await client.query('ROLLBACK').catch(() => {});
    throw err;
  } finally {
    client.release();
  }
}

/** Süresi dolan ve alıcısı kalmayan ses kayıtlarını siler. */
async function cleanup() {
  await pool.query("DELETE FROM talk_stats WHERE week < now() - interval '30 days'");
  await pool.query('DELETE FROM invites WHERE expires_at < now()');
  await pool.query('DELETE FROM password_resets WHERE expires_at < now()');
  await pool.query(`DELETE FROM messages m WHERE created_at < now() - interval '7 days'
    OR NOT EXISTS (SELECT 1 FROM message_recipients r WHERE r.message_id = m.id)
    OR (created_at < now() - interval '1 day'
      AND NOT EXISTS (SELECT 1 FROM message_recipients r WHERE r.message_id = m.id AND NOT r.live))`);
}

module.exports = {
  THIS_WEEK: "date_trunc('week', now() AT TIME ZONE 'Europe/Istanbul')::date",
  rows,
  transaction,
  cleanup,
  init: () => pool.query(SCHEMA),
  close: () => pool.end()
};
