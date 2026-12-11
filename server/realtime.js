/**
 * Canlı konuşma. İstemci önce {type:'auth', token} gönderir.
 * İstemciden: talk_start {kind:'user'|'group', id}, talk_stop, keepalive, ikili ses çerçeveleri
 *             emoji {kind, id, emoji}, nudge {id}, quiet {on}, location {kind, id, lat, lon, acc}
 *             sos {ids?, lat?, lon?, acc?}, sos_location {lat, lon, acc}, sos_cancel, sos_seen {fromId}
 * Sunucudan:  emoji {from, kind, id, emoji}, nudge {from, kind, id}, ready, auth_failed, refresh, talk_granted {live, missed}, talk_denied {reason},
 *             talk_ended {reason}, notice {text}, hear_start {from, kind, id, name}, hear_end
 *             sos {from, fromId, phone, at, lat?, lon?, acc?}, sos_location {fromId, ...}, sos_cancel {from, fromId},
 *             sos_sent {count}, sos_seen {from, fromId}
 * Ses: 20 ms'lik IMA ADPCM çerçeveleri (4 bayt başlık + 160 bayt, 16 kHz mono).
 */
const WebSocket = require('ws');
const db = require('./db');
const { Limiter } = require('./auth');
const { isEmoji, displayName } = require('./emoji');
const createCalls = require('./calls');
const push = require('./push');

const FRAME_BYTES = 164;
const FRAME_MS = 20;
const MAX_TALK_MS = 60 * 1000;
const MAX_FRAMES = MAX_TALK_MS / FRAME_MS + 100;
const MIN_STORED_MS = 400;
const SILENCE_MS = 4000; // Söz alıp ses göndermeyen kanalı kilitlemesin
const MAX_BACKLOG_BYTES = 64 * 1024;
const MAX_STORED_PER_SENDER = 10 * 1024 * 1024;
const AUTH_TIMEOUT_MS = 10 * 1000;

const emojiLimit = new Limiter(60, 10 * 60 * 1000);
const nudgePairs = new Limiter(1, 15 * 1000);
const nudgeLimit = new Limiter(20, 60 * 60 * 1000);
const sosLimit = new Limiter(3, 10 * 60 * 1000);
const locationLimit = new Limiter(20, 10 * 60 * 1000);
const SOS_KEEP_MS = 30 * 60 * 1000; // Bu süre içinde bağlanan alıcıya SOS yine ulaşır

const sosAlerts = new Map(); // gönderenin id'si -> açık SOS

const online = new Map(); // userId -> ws
const groupTalks = new Map(); // groupId -> talk

const send = (ws, payload) => {
  if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(payload));
};

const calls = createCalls({
  find: (userId) => online.get(userId),
  // Çevrimdışı ama telefonu uyandırılabiliyorsa arama çalmaya devam eder; bağlanınca ona da gider
  wake: (userId) => {
    if (!push.canWake(userId)) return false;
    push.wake([userId], 'call', 0);
    return true;
  },
  send,
  missed: (callerId, calleeId) => storeEmoji(callerId, null, '📹', [calleeId])
    .catch((err) => console.warn('Cevapsız arama yazılamadı:', err.message))
});

function presence(userId, availability) {
  const ws = online.get(userId);
  if (!ws) return 'offline';
  return availability === 'busy' || ws.quiet ? 'busy' : 'online';
}

/** Meşgul değil ve gece sessiz saatinde değil. */
const available = (ws) => ws.user.status === 'available' && !ws.quiet;

function refresh(userIds) {
  for (const id of new Set(userIds)) {
    const ws = online.get(id);
    if (ws) send(ws, { type: 'refresh' });
  }
}

function updateUser(userId, changes) {
  const ws = online.get(userId);
  if (ws) Object.assign(ws.user, changes);
}

function kick(userId) {
  const ws = online.get(userId);
  if (!ws) return;
  send(ws, { type: 'auth_failed' });
  ws.close();
}

async function resolveTarget(user, kind, id) {
  if (!Number.isInteger(id)) return null;
  if (kind === 'user') {
    const rows = await db.rows(`SELECT 1 FROM contacts
      WHERE user_id = $1 AND peer_id = $2 AND status = 'accepted'`, [user.id, id]);
    // Alıcı tarafında sohbet, konuşanın adıyla görünür
    return rows.length ? { recipients: [id], conversation: { kind, id: user.id, name: displayName(user) } } : null;
  }
  if (kind === 'group') {
    const rows = await db.rows(`SELECT m.user_id, g.name FROM group_members m
      JOIN groups g ON g.id = m.group_id WHERE g.id = $1`, [id]);
    if (!rows.some((r) => r.user_id === user.id)) return null;
    return {
      groupId: id,
      recipients: rows.map((r) => r.user_id).filter((uid) => uid !== user.id),
      conversation: { kind, id, name: rows[0].name }
    };
  }
  return null;
}

async function startTalk(ws, { kind, id }) {
  if (ws.talk) return;
  const deny = (reason) => send(ws, { type: 'talk_denied', reason });
  const target = await resolveTarget(ws.user, kind, id);
  if (!target) return deny('Bu kişi veya grupla konuşamazsın');
  if (calls.inCall(ws.user.id)) return deny('Görüntülü görüşmedesin');
  if (ws.hearing) return deny(`${displayName(ws.hearing.speaker.user)} konuşuyor`);
  const current = target.groupId && groupTalks.get(target.groupId);
  if (current) return deny(`${displayName(current.speaker.user)} konuşuyor`);

  const now = Date.now();
  const talk = {
    speaker: ws, groupId: target.groupId || null, live: new Set(), missed: new Set(), heardBy: new Set(),
    frames: [], startedAt: now, lastAudioAt: now
  };
  for (const userId of target.recipients) {
    const peer = online.get(userId);
    if (peer && available(peer) && !peer.hearing && !peer.talk &&
        !calls.inCall(userId)) {
      talk.live.add(peer);
      talk.heardBy.add(userId);
      peer.hearing = talk;
      send(peer, { type: 'hear_start', from: displayName(ws.user), fromId: ws.user.id, ...target.conversation });
    } else {
      talk.missed.add(userId);
    }
  }
  ws.talk = talk;
  if (talk.groupId) groupTalks.set(talk.groupId, talk);
  push.wake(target.recipients.filter((id) => !online.has(id)), 'talk');
  send(ws, { type: 'talk_granted', live: talk.live.size, missed: talk.missed.size });
}

function endTalk(ws, reason) {
  const { talk } = ws;
  if (!talk) return;
  ws.talk = null;
  if (talk.groupId) groupTalks.delete(talk.groupId);
  for (const peer of talk.live) {
    peer.hearing = null;
    send(peer, { type: 'hear_end' });
  }
  if (reason) send(ws, { type: 'talk_ended', reason });
  if (talk.groupId && talk.frames.length) {
    countTalk(talk).catch((err) => console.warn('Süre yazılamadı:', err.message));
  }
  storeTalk(talk).catch((err) => console.error('Ses kaydedilemedi:', err.message));
}

/** Kaçıranlar için sesli mesaj, duyanlar için 24 saatlik geçmiş. */
async function storeTalk(talk) {
  const durationMs = talk.frames.length * FRAME_MS;
  const sender = talk.speaker.user;
  const missed = [...talk.missed];
  const live = [...talk.heardBy].filter((id) => !talk.missed.has(id));
  if ((!missed.length && !live.length) || durationMs < MIN_STORED_MS || !sender) return;
  const audio = Buffer.concat(talk.frames);
  const [{ used }] = await db.rows(
    'SELECT coalesce(sum(octet_length(audio)), 0)::int AS used FROM messages WHERE sender_id = $1', [sender.id]);
  if (used + audio.length > MAX_STORED_PER_SENDER) {
    if (missed.length) send(talk.speaker, { type: 'notice', text: 'Sesli mesaj kotan doldu, mesaj bırakılamadı' });
    return;
  }
  // Konuşma sırasında hesabını silen alıcı kaydı bozmasın diye alıcılar users üzerinden seçilir
  await db.rows(`WITH m AS (
      INSERT INTO messages (sender_id, group_id, audio, duration_ms) VALUES ($1, $2, $3, $4) RETURNING id)
    INSERT INTO message_recipients (message_id, user_id, live, heard)
    SELECT m.id, u.id, u.id = ANY($6), u.id = ANY($6) FROM m, users u WHERE u.id = ANY($5) OR u.id = ANY($6)`,
  [sender.id, talk.groupId, audio, durationMs, missed, live]);
  if (missed.length) refresh(missed);
}

/** Haftanın gevezesi için grup konuşma süresini toplar. */
const countTalk = (talk) => db.rows(`INSERT INTO talk_stats (group_id, user_id, week, ms)
  VALUES ($1, $2, ${db.THIS_WEEK}, $3)
  ON CONFLICT (group_id, week, user_id) DO UPDATE SET ms = talk_stats.ms + EXCLUDED.ms`,
[talk.groupId, talk.speaker.user.id, talk.frames.length * FRAME_MS]);

/** Çevrimiçi olana anında gider, diğerlerinin Kaçırılan listesine düşer. */
async function sendEmoji(ws, { kind, id, emoji }) {
  const notice = (text) => send(ws, { type: 'notice', text });
  if (!isEmoji(emoji)) return;
  if (emojiLimit.blocked(ws.user.id)) return notice('Biraz yavaş, çok fazla emoji gönderdin');
  emojiLimit.add(ws.user.id);
  const target = await resolveTarget(ws.user, kind, id);
  if (!target) return notice('Bu kişiye veya gruba gönderemezsin');
  const missed = [];
  for (const userId of target.recipients) {
    const peer = online.get(userId);
    if (peer && available(peer)) {
      send(peer, { type: 'emoji', from: displayName(ws.user), fromId: ws.user.id, ...target.conversation, emoji });
    } else {
      missed.push(userId);
    }
  }
  if (missed.length) await storeEmoji(ws.user.id, target.groupId || null, emoji, missed);
  return undefined;
}

async function storeEmoji(senderId, groupId, emoji, userIds) {
  await db.rows(`WITH m AS (
      INSERT INTO messages (sender_id, group_id, audio, duration_ms, emoji) VALUES ($1, $2, '', 0, $3) RETURNING id)
    INSERT INTO message_recipients (message_id, user_id)
    SELECT m.id, u.id FROM m, users u WHERE u.id = ANY($4)`,
  [senderId, groupId, emoji, userIds]);
  refresh(userIds);
}

/** Karşı tarafın telefonunu titretir; yalnızca birebir ve sınırlı sayıda. */
async function nudge(ws, { id }) {
  const notice = (text) => send(ws, { type: 'notice', text });
  const target = await resolveTarget(ws.user, 'user', id);
  if (!target) return notice('Bu kişiyi dürtemezsin');
  const peer = online.get(id);
  if (!peer && push.canWake(id)) {
    push.wake([id], 'nudge');
    return notice('Çevrimdışı; telefonu uyandırılıyor, birazdan tekrar dene');
  }
  if (!peer) return notice('Çevrimdışı, dürtülemedi');
  if (peer.user.status !== 'available') return notice('Meşgul, dürtülemedi');
  if (peer.quiet) return notice('Sessiz saatinde, dürtülemedi');
  const pair = `${ws.user.id}:${id}`;
  if (nudgePairs.blocked(pair) || nudgeLimit.blocked(ws.user.id)) return notice('Az önce dürttün, biraz bekle');
  nudgePairs.add(pair);
  nudgeLimit.add(ws.user.id);
  send(peer, { type: 'nudge', from: displayName(ws.user), fromId: ws.user.id, ...target.conversation });
  return notice('Dürttün 👉');
}

/** Konumu birebir ya da gruba gönderir; herkesin geçmişine, kaçıranların Kaçırılan listesine düşer. */
async function sendLocation(ws, message) {
  const notice = (text) => send(ws, { type: 'notice', text });
  const location = cleanLocation(message);
  if (location.lat === undefined) return notice('Konum alınamadı');
  if (locationLimit.blocked(ws.user.id)) return notice('Çok sık konum gönderdin, biraz bekle');
  locationLimit.add(ws.user.id);
  const target = await resolveTarget(ws.user, message.kind, message.id);
  if (!target) return notice('Bu kişiye veya gruba gönderemezsin');
  const live = [];
  const missed = [];
  for (const userId of target.recipients) {
    const peer = online.get(userId);
    if (peer && available(peer)) {
      live.push(userId);
      send(peer, { type: 'location', from: displayName(ws.user), fromId: ws.user.id, ...target.conversation, ...location });
    } else {
      missed.push(userId);
    }
  }
  await db.rows(`WITH m AS (
      INSERT INTO messages (sender_id, group_id, audio, duration_ms, emoji, lat, lon)
      VALUES ($1, $2, '', 0, '📍', $3, $4) RETURNING id)
    INSERT INTO message_recipients (message_id, user_id, live, heard)
    SELECT m.id, u.id, u.id = ANY($6), u.id = ANY($6) FROM m, users u WHERE u.id = ANY($5) OR u.id = ANY($6)`,
  [ws.user.id, target.groupId || null, location.lat, location.lon, missed, live]);
  if (missed.length) refresh(missed);
  push.wake(missed.filter((id) => !online.has(id)), 'location');
  return notice('📍 Konumun gönderildi');
}

// --- Acil durum ---

function cleanLocation({ lat, lon, acc }) {
  const ok = (v, max) => typeof v === 'number' && Number.isFinite(v) && Math.abs(v) <= max;
  if (!ok(lat, 90) || !ok(lon, 180)) return {};
  return { lat, lon, acc: ok(acc, 100000) ? Math.round(Math.abs(acc)) : null };
}

const sosPayload = (alert) => ({
  type: 'sos', from: alert.from, fromId: alert.fromId, phone: alert.phone, at: alert.at,
  ...(alert.lat !== undefined && { lat: alert.lat, lon: alert.lon, acc: alert.acc })
});

/** Sessiz saat ve meşgul durumuna bakmadan seçilen kişilere alarm gönderir. */
async function sendSos(ws, message) {
  const notice = (text) => send(ws, { type: 'notice', text });
  if (sosLimit.blocked(ws.user.id)) return notice('Az önce SOS gönderdin, biraz bekle');
  const contacts = (await db.rows(`SELECT peer_id FROM contacts WHERE user_id = $1 AND status = 'accepted'`,
    [ws.user.id])).map((r) => r.peer_id);
  const chosen = Array.isArray(message.ids) ? contacts.filter((id) => message.ids.includes(id)) : [];
  const targets = chosen.length ? chosen : contacts;
  if (!targets.length) return notice('SOS gidecek kimse yok, önce kişi ekle');
  sosLimit.add(ws.user.id);
  const alert = {
    fromId: ws.user.id, from: displayName(ws.user), phone: ws.user.phone, at: Date.now(),
    recipients: new Set(targets), seen: new Set(), messageId: null, ...cleanLocation(message)
  };
  sosAlerts.set(ws.user.id, alert);
  setTimeout(() => { if (sosAlerts.get(alert.fromId) === alert) sosAlerts.delete(alert.fromId); }, SOS_KEEP_MS).unref();
  const offline = [];
  for (const id of targets) {
    const peer = online.get(id);
    if (peer) send(peer, sosPayload(alert));
    else offline.push(id);
  }
  push.wake(offline, 'sos', 0);
  send(ws, { type: 'sos_sent', count: targets.length });
  // Çevrimdışı olanların Kaçırılan listesinde de görünsün
  if (offline.length) {
    const [row] = await db.rows(`WITH m AS (
        INSERT INTO messages (sender_id, audio, duration_ms, emoji) VALUES ($1, '', 0, '🆘') RETURNING id),
      r AS (INSERT INTO message_recipients (message_id, user_id)
        SELECT m.id, u.id FROM m, users u WHERE u.id = ANY($2))
      SELECT id FROM m`, [ws.user.id, offline]);
    alert.messageId = row.id;
    refresh(offline);
  }
  return undefined;
}

function updateSos(ws, message) {
  const alert = sosAlerts.get(ws.user.id);
  const location = cleanLocation(message);
  if (!alert || location.lat === undefined) return;
  Object.assign(alert, location);
  for (const id of alert.recipients) {
    const peer = online.get(id);
    if (peer) send(peer, { type: 'sos_location', fromId: alert.fromId, ...location });
  }
}

/** "Yanlışlıkla bastım": herkesin alarmı susar. */
async function cancelSos(ws) {
  const alert = sosAlerts.get(ws.user.id);
  if (!alert) return;
  sosAlerts.delete(ws.user.id);
  for (const id of alert.recipients) {
    const peer = online.get(id);
    if (peer) send(peer, { type: 'sos_cancel', from: alert.from, fromId: alert.fromId });
  }
  if (alert.messageId) {
    await db.rows('DELETE FROM messages WHERE id = $1', [alert.messageId]);
    refresh([...alert.recipients]);
  }
  send(ws, { type: 'notice', text: 'SOS iptal edildi, herkese yanlış alarm olduğu bildirildi' });
}

/** Alıcı alarmı gördü; gönderen kimin gördüğünü bilsin. */
function sosSeen(ws, { fromId }) {
  const alert = sosAlerts.get(fromId);
  if (!alert || !alert.recipients.has(ws.user.id) || alert.seen.has(ws.user.id)) return;
  alert.seen.add(ws.user.id);
  const sender = online.get(fromId);
  if (sender) send(sender, { type: 'sos_seen', from: displayName(ws.user), fromId: ws.user.id });
}

/** Bağlanınca henüz görmediği SOS varsa ona da gider. */
function deliverPendingSos(ws) {
  for (const alert of sosAlerts.values()) {
    if (alert.recipients.has(ws.user.id) && !alert.seen.has(ws.user.id)) send(ws, sosPayload(alert));
  }
}

function setQuiet(ws, on, api) {
  const quiet = on === true;
  if (ws.quiet === quiet) return;
  ws.quiet = quiet;
  announce(ws.user.id, api);
}

function relayAudio(ws, data) {
  const { talk } = ws;
  if (!talk || data.length !== FRAME_BYTES || talk.frames.length >= MAX_FRAMES) return;
  talk.lastAudioAt = Date.now();
  talk.frames.push(data);
  for (const peer of talk.live) {
    if (peer.readyState === WebSocket.OPEN && peer.bufferedAmount < MAX_BACKLOG_BYTES) {
      peer.send(data, { binary: true });
    }
  }
}

function disconnect(ws, api) {
  if (!ws.user) return;
  endTalk(ws);
  if (ws.hearing) {
    // Yarıda kopan dinleyici konuşmanın tamamını sonradan dinleyebilsin
    ws.hearing.live.delete(ws);
    ws.hearing.missed.add(ws.user.id);
    ws.hearing = null;
  }
  if (online.get(ws.user.id) === ws) {
    const id = ws.user.id;
    online.delete(id);
    calls.disconnected(id);
    // Önce son görülme yazılır ki duyurulan listede doğru zaman olsun
    Promise.resolve(api.seen && api.seen(id))
      .catch((err) => console.warn('Son görülme yazılamadı:', err.message))
      .then(() => announce(id, api));
  }
}

const announce = (userId, api) => api.relatedUserIds(userId).then(refresh)
  .catch((err) => console.warn('Durum duyurulamadı:', err.message));

/** Telefonun kendi bildirdiği durum: "5.0.2 · Xiaomi · pil kısıtlı" gibi kısa bir yazı. */
function deviceText(device) {
  if (!device || typeof device !== 'object') return 'eski sürüm';
  const clean = (v) => String(v ?? '').replace(/[^\p{L}\p{N} .\-]/gu, '').slice(0, 20);
  return [clean(device.version), clean(device.brand), device.battery === false ? 'pil kısıtlı' : null]
    .filter(Boolean).join(' · ');
}

async function login(ws, { token, video, device, quiet }, api) {
  ws.video = video === true; // Eski sürümler görüntülü aramayı bilmez
  ws.quiet = quiet === true;
  const user = await api.authenticate(typeof token === 'string' ? token : '');
  if (ws.readyState !== WebSocket.OPEN) return;
  if (!user) {
    send(ws, { type: 'auth_failed' });
    ws.close();
    return;
  }
  const old = online.get(user.id);
  ws.user = user;
  online.set(user.id, ws);
  if (old) {
    disconnect(old, api);
    old.user = null;
    old.terminate();
  }
  send(ws, { type: 'ready' });
  if (api.seen) api.seen(user.id, deviceText(device)).catch((err) => console.warn('Son görülme yazılamadı:', err.message));
  calls.connected(user.id);
  deliverPendingSos(ws);
  announce(user.id, api);
}

function attach(server, api) {
  const wss = new WebSocket.Server({ server, path: '/ws', maxPayload: 32 * 1024 });

  wss.on('connection', (ws) => {
    Object.assign(ws, { user: null, talk: null, hearing: null, isAlive: true, quiet: false });
    let queue = Promise.resolve(); // Komutlar geliş sırasıyla işlenir
    let queued = 0;
    const enqueue = (fn) => {
      queued++;
      queue = queue.then(fn).catch((err) => {
        console.error('Komut hatası:', err.message);
        ws.terminate(); // İstemci yeniden bağlanıp temiz başlar
      }).finally(() => queued--);
    };
    const authTimer = setTimeout(() => { if (!ws.user) ws.terminate(); }, AUTH_TIMEOUT_MS);

    ws.on('pong', () => { ws.isAlive = true; });
    ws.on('error', (err) => console.warn('Soket hatası:', err.message));
    ws.on('close', () => {
      clearTimeout(authTimer);
      enqueue(() => disconnect(ws, api));
    });
    ws.on('message', (data, isBinary) => {
      if (isBinary) return relayAudio(ws, data);
      if (queued > 50) return ws.terminate();
      let message;
      try {
        message = JSON.parse(data.toString('utf8'));
      } catch {
        return undefined;
      }
      if (!message) return undefined;
      return enqueue(() => {
        if (message.type === 'auth' && !ws.user) return login(ws, message, api);
        if (!ws.user || ws.readyState !== WebSocket.OPEN) return undefined;
        if (message.type === 'talk_start') return startTalk(ws, message);
        if (message.type === 'talk_stop') return endTalk(ws);
        if (message.type === 'call_start') {
          return resolveTarget(ws.user, 'user', message.id).then((t) => calls.start(ws, message.id, Boolean(t)));
        }
        if (message.type === 'call_alerting') return calls.alerting(ws, message.callId);
        if (message.type === 'call_accept') return calls.accept(ws, message.callId);
        if (message.type === 'call_end') return calls.hangUp(ws, message.callId);
        if (message.type === 'call_signal') return calls.signal(ws, message);
        if (message.type === 'emoji') return sendEmoji(ws, message);
        if (message.type === 'nudge') return nudge(ws, message);
        if (message.type === 'quiet') return setQuiet(ws, message.on, api);
        if (message.type === 'location') return sendLocation(ws, message);
        if (message.type === 'sos') return sendSos(ws, message);
        if (message.type === 'sos_location') return updateSos(ws, message);
        if (message.type === 'sos_cancel') return cancelSos(ws);
        if (message.type === 'sos_seen') return sosSeen(ws, message);
        return undefined;
      });
    });
  });

  // Kopuk bağlantıları temizle
  const pinger = setInterval(() => {
    for (const ws of wss.clients) {
      if (!ws.isAlive) {
        ws.terminate();
        continue;
      }
      ws.isAlive = false;
      ws.ping();
    }
  }, 15000);

  const waker = setInterval(() => {
    push.keepAlive((id) => online.has(id)).catch((err) => console.warn('Uyandırma hatası:', err.message));
  }, 10 * 60 * 1000);

  const watchdog = setInterval(() => {
    const now = Date.now();
    for (const ws of online.values()) {
      if (!ws.talk) continue;
      if (now - ws.talk.startedAt > MAX_TALK_MS) endTalk(ws, 'Bir seferde en fazla 1 dakika konuşabilirsin');
      else if (now - ws.talk.lastAudioAt > SILENCE_MS) endTalk(ws, 'Ses gelmediği için konuşma kesildi');
    }
  }, 1000);

  return () => {
    clearInterval(pinger);
    clearInterval(watchdog);
    clearInterval(waker);
    for (const ws of wss.clients) ws.terminate();
  };
}

module.exports = { attach, presence, refresh, updateUser, kick };
