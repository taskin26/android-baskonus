const db = require('./db');
const realtime = require('./realtime');
const push = require('./push');
const mail = require('./mail');
const { isEmoji, displayName } = require('./emoji');
const {
  hashPassword, checkPassword, newToken, newInviteCode, sha256, safeEqual, normalizePhone, Limiter
} = require('./auth');

const MAX_GROUP_MEMBERS = 150;
const MAX_GROUPS = 50;
const MAX_CONTACTS = 500;

const loginFailures = new Limiter(10, 15 * 60 * 1000);
const inviteFailures = new Limiter(100, 60 * 60 * 1000);
const resetRequests = new Limiter(3, 60 * 60 * 1000);
const emailChanges = new Limiter(5, 24 * 60 * 60 * 1000);
const allMails = new Limiter(90, 24 * 60 * 60 * 1000); // Gmail günde 100 e-postaya izin verir
const contactAdds = new Limiter(30, 60 * 60 * 1000);

class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}
const fail = (status, message) => { throw new ApiError(status, message); };

function cleanName(value, label) {
  const name = String(value || '').replace(/\s+/g, ' ').trim();
  if (name.length < 2 || name.length > 40) fail(400, `${label} 2-40 karakter olmalı`);
  return name;
}
/** Boş gelirse takma ad silinir. */
function cleanNickname(value) {
  const name = String(value ?? '').replace(/\s+/g, ' ').trim();
  if (!name) return null;
  if (name.length > 40) fail(400, 'Ad en fazla 40 karakter olabilir');
  return name;
}
function cleanId(value) {
  const id = Number(value);
  if (!Number.isInteger(id) || id < 1 || id > 2147483647) fail(400, 'Geçersiz istek');
  return id;
}
function cleanPassword(value) {
  const password = String(value || '');
  if (password.length < 8 || password.length > 100) fail(400, 'Şifre en az 8 karakter olmalı');
  return password;
}
/** Boşsa null döner. */
function cleanEmail(value) {
  const email = String(value || '').trim().toLowerCase();
  if (!email) return null;
  if (email.length > 100 || !/^[^\s@,;<>"]+@[^\s@,;<>"]+\.[a-z]{2,}$/.test(email)) fail(400, 'E-posta adresi geçersiz');
  return email;
}
const MAX_PHOTO_BYTES = 80 * 1024;
/** "04-23" biçiminde; boşsa null. */
function cleanBirthday(value) {
  if (!value) return null;
  const text = String(value);
  const match = /^(\d{2})-(\d{2})$/.exec(text);
  const date = match && new Date(Date.UTC(2024, Number(match[1]) - 1, Number(match[2])));
  if (!date || date.getUTCMonth() !== Number(match[1]) - 1 || date.getUTCDate() !== Number(match[2])) {
    fail(400, 'Doğum günü geçersiz');
  }
  return text;
}
const cleanPhone = (value) => normalizePhone(value) || fail(400, 'Telefon numarası geçersiz');

async function authenticate(token) {
  if (!token) return null;
  const [user] = await db.rows(
    `SELECT id, phone, name, status, email, emoji, birthday,
      CASE WHEN photo IS NULL THEN 0 ELSE photo_v END AS photo
     FROM users WHERE token_hash = $1`, [sha256(token)]);
  return user || null;
}

const groupMemberIds = async (groupId) =>
  (await db.rows('SELECT user_id FROM group_members WHERE group_id = $1', [groupId]))
    .map((r) => r.user_id);

/** Bağlanınca ve kopunca çağrılır. device yalnızca bağlanırken gelir. */
async function seen(userId, device) {
  if (device === undefined) {
    await db.rows('UPDATE users SET last_seen = now() WHERE id = $1', [userId]);
  } else {
    await db.rows('UPDATE users SET last_seen = now(), device = $2 WHERE id = $1', [userId, device]);
  }
}

async function relatedUserIds(userId) {
  return (await db.rows(`
    SELECT peer_id AS id FROM contacts WHERE user_id = $1 AND status = 'accepted'
    UNION SELECT b.user_id FROM group_members a JOIN group_members b USING (group_id)
      WHERE a.user_id = $1`, [userId])).map((r) => r.id);
}

async function requireMember(groupId, userId) {
  const ids = await groupMemberIds(groupId);
  if (!ids.includes(userId)) fail(404, 'Grup bulunamadı');
  return ids;
}

async function requireContacts(userId, ids) {
  const found = await db.rows(
    `SELECT 1 FROM contacts WHERE user_id = $1 AND status = 'accepted' AND peer_id = ANY($2)`,
    [userId, ids]);
  if (found.length !== ids.length) fail(400, 'Yalnızca kişi listendekileri ekleyebilirsin');
}

/** Kişisel davetin sahibini döner; kod geçersiz veya süresi dolmuşsa undefined. */
const inviterOf = async (code) => (await db.rows(
  `SELECT u.id, u.name FROM invites i JOIN users u ON u.id = i.user_id
   WHERE i.code = $1 AND i.expires_at > now()`, [code]))[0];

const isValidInvite = async (code) =>
  safeEqual(code, process.env.INVITE_CODE) || Boolean(await inviterOf(code));

/** Davet eden ile geleni onay beklemeden kişi yapar; aralarında engel varsa dokunmaz. */
async function connectInvited(inviterId, userId) {
  if (inviterId === userId) return;
  await db.rows(`INSERT INTO contacts
    SELECT a, b, 'accepted' FROM (VALUES ($1::int, $2::int), ($2, $1)) AS pair (a, b)
    WHERE NOT EXISTS (SELECT 1 FROM contacts WHERE status = 'blocked'
      AND ((user_id = $1 AND peer_id = $2) OR (user_id = $2 AND peer_id = $1)))
    ON CONFLICT (user_id, peer_id) DO UPDATE SET status = 'accepted'`, [inviterId, userId]);
  realtime.refresh([inviterId, userId]);
}

/** Şifre yenileme isteklerini yanıtlayan kişi; ADMIN_PHONE ayarlı değilse null. */
const adminPhone = normalizePhone(process.env.ADMIN_PHONE);

const publicUrl = (process.env.PUBLIC_URL || process.env.RENDER_EXTERNAL_URL || '').replace(/\/$/, '');

async function sendMail(to, subject, text) {
  if (allMails.blocked('all')) throw new Error('Günlük e-posta sınırı doldu');
  allMails.add('all');
  await mail.send(to, subject, text);
}

/** Yenileme bağlantısını e-postayla yollar. Gönderilemezse istek yöneticiye kalır. */
async function mailReset(user) {
  const code = newInviteCode();
  await sendMail(user.email, 'Bas Konuş şifre yenileme',
    `Merhaba ${user.name},\n\nYeni şifreni belirlemek için bu bağlantıyı 30 dakika içinde telefonunda aç:\n` +
    `${publicUrl}/sifre/${code}\n\nBunu sen istemediysen hiçbir şey yapma, şifren değişmez.`);
  await db.rows(`UPDATE password_resets SET code_hash = $1, expires_at = now() + interval '30 minutes'
    WHERE user_id = $2`, [sha256(code), user.id]);
}

/** Yenileme kodunun ait olduğu kullanıcı; geçersizse undefined. */
async function resetTarget(code) {
  // Yönetici kendi şifresini unutursa Render'da ADMIN_RESET_CODE tanımlayıp onu kullanır
  const ownerCode = (process.env.ADMIN_RESET_CODE || '').trim();
  if (adminPhone && ownerCode.length >= 12 && safeEqual(code, ownerCode)) {
    return (await db.rows('SELECT id, phone FROM users WHERE phone = $1', [adminPhone]))[0];
  }
  return (await db.rows(`SELECT u.id, u.phone FROM password_resets r JOIN users u ON u.id = r.user_id
    WHERE r.code_hash = $1 AND r.expires_at > now()`, [sha256(code)]))[0];
}

// Oturum gerektirmeyen işlemler
const open = {
  async register(body) {
    if (inviteFailures.blocked('all')) fail(429, 'Çok fazla deneme yapıldı, sonra tekrar dene');
    const invite = String(body.invite || '').trim();
    const inviter = await inviterOf(invite);
    if (!inviter && !(await isValidInvite(invite))) {
      inviteFailures.add('all');
      fail(403, 'Davet kodu yanlış veya süresi dolmuş');
    }
    const phone = cleanPhone(body.phone);
    const name = cleanName(body.name, 'Ad');
    const email = cleanEmail(body.email);
    const password = await hashPassword(cleanPassword(body.password));
    const token = newToken();
    const created = await db.rows(
      `INSERT INTO users (phone, name, password, token_hash, email) VALUES ($1, $2, $3, $4, $5)
       ON CONFLICT (phone) DO NOTHING RETURNING id`, [phone, name, password, sha256(token), email]);
    if (!created.length) fail(409, 'Bu numara zaten kayıtlı, giriş yap');
    if (inviter) await connectInvited(inviter.id, created[0].id);
    return { token };
  },

  async login(body) {
    const phone = cleanPhone(body.phone);
    if (loginFailures.blocked(phone)) fail(429, 'Çok fazla yanlış deneme, 15 dakika sonra tekrar dene');
    loginFailures.add(phone); // Eşzamanlı denemeler sınırı aşamasın diye önceden sayılır
    const [user] = await db.rows('SELECT id, password FROM users WHERE phone = $1', [phone]);
    if (!user || !(await checkPassword(String(body.password || ''), user.password))) {
      fail(401, 'Numara veya şifre yanlış');
    }
    loginFailures.hits.delete(phone);
    const token = newToken();
    await db.rows('UPDATE users SET token_hash = $1 WHERE id = $2', [sha256(token), user.id]);
    realtime.kick(user.id); // Tek cihazda oturum: eski cihaz düşer
    return { token };
  },

  /** Bağlantıyı kurtarma e-postasına yollar; e-posta yoksa isteği yöneticiye iletir. Numara kayıtlı olmasa da aynı cevap döner. */
  async forgot_password(body) {
    if (!adminPhone && !mail.enabled) fail(503, 'Şifre yenileme henüz açılmadı, uygulama yöneticisine ulaş');
    const phone = cleanPhone(body.phone);
    if (resetRequests.blocked(phone)) fail(429, 'Çok fazla istek gönderdin, bir saat sonra tekrar dene');
    resetRequests.add(phone);
    const [user] = await db.rows('SELECT id, name, email FROM users WHERE phone = $1', [phone]);
    if (!user) return;
    await db.rows(`INSERT INTO password_resets (user_id, expires_at) VALUES ($1, now() + interval '1 day')
      ON CONFLICT (user_id) DO UPDATE SET code_hash = NULL, expires_at = EXCLUDED.expires_at`, [user.id]);
    const notifyAdmin = async () => {
      const [admin] = await db.rows('SELECT id FROM users WHERE phone = $1', [adminPhone]);
      if (admin) realtime.refresh([admin.id]);
    };
    // Cevap beklemez; süre farkından numaranın kayıtlı olup olmadığı anlaşılmasın
    (user.email && mail.enabled ? mailReset(user) : notifyAdmin()).catch((err) => {
      console.warn(err.message);
      return notifyAdmin();
    }).catch((err) => console.warn(err.message));
  },

  async reset_password(body) {
    const password = cleanPassword(body.password);
    const user = await resetTarget(String(body.code || ''));
    if (!user) fail(403, 'Bağlantının süresi dolmuş, yeniden iste');
    const token = newToken();
    await db.rows('UPDATE users SET password = $1, token_hash = $2 WHERE id = $3',
      [await hashPassword(password), sha256(token), user.id]);
    await db.rows('DELETE FROM password_resets WHERE user_id = $1', [user.id]);
    loginFailures.hits.delete(user.phone);
    realtime.kick(user.id);
    return { token };
  }
};

// Oturum gerektiren işlemler
const authed = {
  async state(user) {
    const [contacts, groups, members, messages, resets, talkers] = await Promise.all([
      db.rows(`SELECT u.id, u.name, u.emoji, u.phone, u.status AS availability, c.status AS relation, c.nickname,
        u.last_seen, u.device, CASE WHEN u.photo IS NULL THEN 0 ELSE u.photo_v END AS photo, u.birthday
        FROM contacts c JOIN users u ON u.id = c.peer_id
        WHERE c.user_id = $1 AND c.status <> 'blocked' ORDER BY lower(u.name)`, [user.id]),
      db.rows(`SELECT g.id, g.name FROM groups g JOIN group_members m ON m.group_id = g.id
        WHERE m.user_id = $1 ORDER BY lower(g.name)`, [user.id]),
      db.rows(`SELECT m.group_id, u.id, u.name, u.emoji, u.status AS availability, u.last_seen, u.device,
        CASE WHEN u.photo IS NULL THEN 0 ELSE u.photo_v END AS photo, u.birthday
        FROM group_members m JOIN users u ON u.id = m.user_id
        WHERE m.group_id IN (SELECT group_id FROM group_members WHERE user_id = $1)
        ORDER BY lower(u.name)`, [user.id]),
      db.rows(`SELECT m.id, m.sender_id AS "senderId", u.name, u.emoji AS "senderEmoji", m.emoji, m.group_id AS "groupId",
          g.name AS "groupName", m.duration_ms AS "durationMs", r.heard, m.lat, m.lon,
          (extract(epoch FROM m.created_at) * 1000)::float8 AS "createdAt"
        FROM message_recipients r JOIN messages m ON m.id = r.message_id
        JOIN users u ON u.id = m.sender_id LEFT JOIN groups g ON g.id = m.group_id
        WHERE r.user_id = $1 AND NOT r.live ORDER BY m.id DESC LIMIT 100`, [user.id]),
      user.phone !== adminPhone ? [] : db.rows(`SELECT u.id, u.name, u.phone
        FROM password_resets r JOIN users u ON u.id = r.user_id
        WHERE r.code_hash IS NULL AND r.expires_at > now() ORDER BY r.expires_at`),
      db.rows(`SELECT DISTINCT ON (s.group_id) s.group_id, s.user_id AS id, s.ms
        FROM talk_stats s JOIN group_members g ON g.group_id = s.group_id AND g.user_id = s.user_id
        WHERE s.week = ${db.THIS_WEEK}
          AND s.group_id IN (SELECT group_id FROM group_members WHERE user_id = $1)
        ORDER BY s.group_id, s.ms DESC`, [user.id])
    ]);
    const admin = Boolean(adminPhone) && user.phone === adminPhone;
    const person = (u) => {
      const presence = realtime.presence(u.id, u.availability);
      return {
        id: u.id,
        name: displayName(u),
        presence,
        ...(presence === 'offline' && u.last_seen && { lastSeen: u.last_seen.getTime() }),
        ...(u.photo && { photo: u.photo }),
        ...(u.birthday && { birthday: u.birthday }),
        // Yönetici, çevrimdışı kalanların nedenini görebilsin
        ...(admin && u.device && { device: u.device })
      };
    };
    return {
      me: user,
      contacts: contacts.map((c) => ({
        ...person(c),
        phone: c.phone,
        relation: c.relation,
        // Uygulama ekranda benim verdiğim adı gösterir, kişinin kendi adı altta kalır
        realName: c.name,
        emoji: c.emoji,
        nickname: c.nickname,
        // Kabul edilmeden karşı tarafın adı ve çevrimiçi durumu gösterilmez
        ...(c.relation === 'outgoing' && { name: c.phone }),
        ...(c.relation !== 'accepted' &&
          { presence: 'offline', lastSeen: undefined, device: undefined, photo: undefined, birthday: undefined })
      })),
      groups: groups.map((g) => ({
        ...g,
        members: members.filter((m) => m.group_id === g.id).map(person),
        topTalker: talkers.filter((t) => t.group_id === g.id).map(({ id, ms }) => ({ id, ms }))[0] || null
      })),
      messages: messages.map(({ name, senderEmoji, ...m }) => ({
        ...m, senderName: displayName({ name, emoji: senderEmoji })
      })),
      resetRequests: resets
    };
  },

  async update_profile(user, body) {
    const name = body.name === undefined ? user.name : cleanName(body.name, 'Ad');
    const status = body.status === undefined ? user.status : body.status;
    if (!['available', 'busy'].includes(status)) fail(400, 'Geçersiz durum');
    const emoji = body.emoji === undefined ? user.emoji : body.emoji || null;
    if (emoji && !isEmoji(emoji)) fail(400, 'Geçersiz emoji');
    const birthday = body.birthday === undefined ? user.birthday : cleanBirthday(body.birthday);
    await db.rows('UPDATE users SET name = $1, status = $2, emoji = $3, birthday = $4 WHERE id = $5',
      [name, status, emoji, birthday, user.id]);
    realtime.updateUser(user.id, { name, status, emoji, birthday });
    realtime.refresh([user.id, ...(await relatedUserIds(user.id))]);
  },

  /** Telefonun Google bildirim jetonu; boşsa silinir. */
  async set_push_token(user, body) {
    const token = body.token ? String(body.token) : null;
    if (token && (token.length > 4096 || !/^[\w:.-]+$/.test(token))) fail(400, 'Geçersiz jeton');
    await push.setToken(user.id, token);
    return { enabled: push.enabled() };
  },

  /** Profil resmini değiştirir; boş gelirse siler. Telefon resmi küçültüp JPEG olarak yollar. */
  async set_photo(user, body) {
    let photo = null;
    if (body.photo) {
      photo = Buffer.from(String(body.photo), 'base64');
      if (photo.length < 100 || photo.length > MAX_PHOTO_BYTES || photo[0] !== 0xff || photo[1] !== 0xd8) {
        fail(400, 'Fotoğraf kullanılamadı, başka bir fotoğraf dene');
      }
    }
    await db.rows('UPDATE users SET photo = $1, photo_v = photo_v + 1 WHERE id = $2', [photo, user.id]);
    realtime.refresh([user.id, ...(await relatedUserIds(user.id))]);
  },

  /** Kişi listemdeki ya da gruplarımdaki birinin profil resmi. */
  async photo(user, body) {
    const id = cleanId(body.id);
    if (id !== user.id && !(await relatedUserIds(user.id)).includes(id)) fail(404, 'Fotoğraf yok');
    const [row] = await db.rows('SELECT photo FROM users WHERE id = $1 AND photo IS NOT NULL', [id]);
    if (!row) fail(404, 'Fotoğraf yok');
    return { photo: row.photo.toString('base64') };
  },

  /** Kurtarma e-postasını değiştirir ve adrese bilgi postası yollar. */
  async set_email(user, body) {
    const email = cleanEmail(body.email);
    if (emailChanges.blocked(user.id)) fail(429, 'Bugün çok fazla değiştirdin, yarın tekrar dene');
    emailChanges.add(user.id);
    await db.rows('UPDATE users SET email = $1 WHERE id = $2', [email, user.id]);
    if (email && mail.enabled) {
      sendMail(email, 'Bas Konuş kurtarma e-postası', `Merhaba ${user.name},\n\n` +
        'Bu adres Bas Konuş hesabının kurtarma e-postası oldu. Şifreni unutursan yenileme bağlantısı buraya gelecek.')
        .catch((err) => console.warn(err.message));
    }
  },

  async logout(user) {
    await db.rows('UPDATE users SET token_hash = NULL WHERE id = $1', [user.id]);
    await push.setToken(user.id, null);
    realtime.kick(user.id);
  },

  async delete_account(user, body) {
    if (loginFailures.blocked(user.phone)) fail(429, 'Çok fazla yanlış deneme, 15 dakika sonra tekrar dene');
    const [row] = await db.rows('SELECT password FROM users WHERE id = $1', [user.id]);
    if (!(await checkPassword(String(body.password || ''), row.password))) {
      loginFailures.add(user.phone);
      fail(403, 'Şifre yanlış');
    }
    const related = await relatedUserIds(user.id);
    await db.rows('DELETE FROM users WHERE id = $1', [user.id]);
    await db.rows('DELETE FROM groups g WHERE NOT EXISTS (SELECT 1 FROM group_members WHERE group_id = g.id)');
    realtime.kick(user.id);
    realtime.refresh(related);
  },

  async add_contact(user, body) {
    const phone = cleanPhone(body.phone);
    const nickname = cleanNickname(body.nickname);
    if (phone === user.phone) fail(400, 'Bu senin numaran');
    if (contactAdds.blocked(user.id)) fail(429, 'Çok fazla kişi ekledin, bir saat sonra tekrar dene');
    contactAdds.add(user.id);
    const [peer] = await db.rows('SELECT id FROM users WHERE phone = $1', [phone]);
    if (!peer) fail(404, 'Bu numara henüz Bas Konuş kullanmıyor');

    const result = await db.transaction(async (q) => {
      // Aynı ikili için eşzamanlı işlemler sıraya girsin
      await q('SELECT pg_advisory_xact_lock($1, $2)', [Math.min(user.id, peer.id), Math.max(user.id, peer.id)]);
      const [{ count }] = await q('SELECT count(*)::int FROM contacts WHERE user_id = $1', [user.id]);
      if (count >= MAX_CONTACTS) fail(400, 'Kişi listen dolu');
      const get = async (a, b) =>
        (await q('SELECT status FROM contacts WHERE user_id = $1 AND peer_id = $2', [a, b]))[0]?.status;
      const set = (a, b, status) => q(
        `INSERT INTO contacts VALUES ($1, $2, $3)
         ON CONFLICT (user_id, peer_id) DO UPDATE SET status = $3`, [a, b, status]);
      const mine = await get(user.id, peer.id);
      const theirs = await get(peer.id, user.id);
      if (mine === 'accepted') return 'accepted';
      if (mine === 'incoming') {
        await set(user.id, peer.id, 'accepted');
        await set(peer.id, user.id, 'accepted');
        return 'accepted';
      }
      await set(user.id, peer.id, 'outgoing');
      // Engellendiyse karşı tarafa hiçbir şey gitmez, engellenen de bunu anlamaz
      if (theirs !== 'blocked') await set(peer.id, user.id, 'incoming');
      return 'outgoing';
    });
    if (nickname) {
      await db.rows('UPDATE contacts SET nickname = $3 WHERE user_id = $1 AND peer_id = $2', [user.id, peer.id, nickname]);
    }
    realtime.refresh([user.id, peer.id]);
    return { relation: result };
  },

  /** Kişisel davet kodu verir; telefon gönderilirse uluslararası biçimini de döner. */
  async create_invite(user, body) {
    const phone = body.phone ? cleanPhone(body.phone) : null;
    const [current] = await db.rows(`SELECT code FROM invites
      WHERE user_id = $1 AND expires_at > now() + interval '3 days' LIMIT 1`, [user.id]);
    if (current) return { code: current.code, phone };
    const code = newInviteCode();
    await db.rows('INSERT INTO invites (code, user_id) VALUES ($1, $2)', [code, user.id]);
    return { code, phone };
  },

  /** Zaten üye olan biri davet bağlantısını açıp onaylarsa. */
  async use_invite(user, body) {
    const inviter = await inviterOf(String(body.code || ''));
    if (!inviter) fail(404, 'Davetin süresi dolmuş, yenisini iste');
    await connectInvited(inviter.id, user.id);
  },

  /** Yönetici, bekleyen isteğe 30 dakikalık tek kullanımlık kod üretir. */
  async create_reset(user, body) {
    if (user.phone !== adminPhone) fail(403, 'Bu işlem için yetkin yok');
    const code = newInviteCode();
    const [row] = await db.rows(`UPDATE password_resets r
      SET code_hash = $1, expires_at = now() + interval '30 minutes'
      FROM users u WHERE u.id = r.user_id AND r.user_id = $2 AND r.expires_at > now()
      RETURNING u.phone`, [sha256(code), cleanId(body.id)]);
    if (!row) fail(404, 'İstek bulunamadı');
    realtime.refresh([user.id]);
    return { code, phone: row.phone };
  },

  async dismiss_reset(user, body) {
    if (user.phone !== adminPhone) fail(403, 'Bu işlem için yetkin yok');
    await db.rows('DELETE FROM password_resets WHERE user_id = $1', [cleanId(body.id)]);
  },

  async accept_contact(user, body) {
    const id = cleanId(body.id);
    await db.transaction(async (q) => {
      const done = await q(`UPDATE contacts SET status = 'accepted'
        WHERE user_id = $1 AND peer_id = $2 AND status = 'incoming' RETURNING 1`, [user.id, id]);
      if (!done.length) fail(404, 'İstek bulunamadı');
      await q(`UPDATE contacts SET status = 'accepted' WHERE user_id = $2 AND peer_id = $1`, [user.id, id]);
    });
    realtime.refresh([user.id, id]);
  },

  /** Kişiye yalnızca benim göreceğim bir ad verir; boş ad silinir. */
  async set_nickname(user, body) {
    const id = cleanId(body.id);
    const nickname = cleanNickname(body.nickname);
    const done = await db.rows(`UPDATE contacts SET nickname = $3
      WHERE user_id = $1 AND peer_id = $2 AND status <> 'blocked' RETURNING 1`, [user.id, id, nickname]);
    if (!done.length) fail(404, 'Kişi bulunamadı');
    realtime.refresh([user.id]);
  },

  /** Kişiyi siler, isteği reddeder veya iptal eder; block=true ise engeller. */
  async remove_contact(user, body) {
    const id = cleanId(body.id);
    await db.transaction(async (q) => {
      const mine = body.block
        ? await q(`UPDATE contacts SET status = 'blocked' WHERE user_id = $1 AND peer_id = $2 RETURNING 1`, [user.id, id])
        : await q('DELETE FROM contacts WHERE user_id = $1 AND peer_id = $2 RETURNING 1', [user.id, id]);
      if (!mine.length) fail(404, 'Kişi bulunamadı');
      await q(`DELETE FROM contacts WHERE user_id = $2 AND peer_id = $1 AND status <> 'blocked'`, [user.id, id]);
    });
    realtime.refresh([user.id, id]);
  },

  async create_group(user, body) {
    const name = cleanName(body.name, 'Grup adı');
    const ids = [...new Set((Array.isArray(body.members) ? body.members : []).map(cleanId))];
    if (!ids.length) fail(400, 'En az bir kişi seç');
    if (ids.length >= MAX_GROUP_MEMBERS) fail(400, `Grup en fazla ${MAX_GROUP_MEMBERS} kişi olabilir`);
    await requireContacts(user.id, ids);
    const [{ count }] = await db.rows('SELECT count(*)::int FROM group_members WHERE user_id = $1', [user.id]);
    if (count >= MAX_GROUPS) fail(400, 'Çok fazla gruptasın');
    const id = await db.transaction(async (q) => {
      const [group] = await q('INSERT INTO groups (name) VALUES ($1) RETURNING id', [name]);
      await q('INSERT INTO group_members SELECT $1, unnest($2::int[])', [group.id, [user.id, ...ids]]);
      return group.id;
    });
    realtime.refresh([user.id, ...ids]);
    return { id };
  },

  async add_member(user, body) {
    const groupId = cleanId(body.groupId);
    const id = cleanId(body.id);
    const members = await requireMember(groupId, user.id);
    if (members.length >= MAX_GROUP_MEMBERS) fail(400, 'Grup dolu');
    await requireContacts(user.id, [id]);
    await db.rows('INSERT INTO group_members VALUES ($1, $2) ON CONFLICT DO NOTHING', [groupId, id]);
    realtime.refresh([...members, id]);
  },

  async leave_group(user, body) {
    const groupId = cleanId(body.groupId);
    const members = await requireMember(groupId, user.id);
    await db.rows('DELETE FROM group_members WHERE group_id = $1 AND user_id = $2', [groupId, user.id]);
    await db.rows(`DELETE FROM groups WHERE id = $1
      AND NOT EXISTS (SELECT 1 FROM group_members WHERE group_id = $1)`, [groupId]);
    realtime.refresh(members);
  },

  /** Ham ses verisini (Buffer) döner. */
  async message_audio(user, body) {
    const [row] = await db.rows(`SELECT m.audio FROM messages m WHERE m.id = $1 AND (m.sender_id = $2
      OR EXISTS (SELECT 1 FROM message_recipients r WHERE r.message_id = m.id AND r.user_id = $2))`,
    [cleanId(body.id), user.id]);
    if (!row) fail(404, 'Ses kaydı bulunamadı');
    return row.audio;
  },

  /** Bir kişiyle ya da grupta son 24 saatte konuşulanlar ve gönderilen konumlar, eskiden yeniye. */
  async history(user, body) {
    const id = cleanId(body.id);
    const columns = `SELECT m.id, m.sender_id AS "senderId", u.name, u.emoji AS "senderEmoji",
        m.duration_ms AS "durationMs", m.lat, m.lon, (extract(epoch FROM m.created_at) * 1000)::float8 AS "createdAt"
      FROM messages m JOIN users u ON u.id = m.sender_id
      WHERE m.created_at > now() - interval '1 day' AND (m.emoji IS NULL OR m.lat IS NOT NULL)`;
    let rows;
    if (body.kind === 'group') {
      await requireMember(id, user.id);
      rows = await db.rows(`${columns} AND m.group_id = $1 ORDER BY m.id DESC LIMIT 100`, [id]);
    } else {
      rows = await db.rows(`${columns} AND m.group_id IS NULL AND (
          (m.sender_id = $1 AND EXISTS (SELECT 1 FROM message_recipients r WHERE r.message_id = m.id AND r.user_id = $2))
          OR (m.sender_id = $2 AND EXISTS (SELECT 1 FROM message_recipients r WHERE r.message_id = m.id AND r.user_id = $1)))
        ORDER BY m.id DESC LIMIT 100`, [user.id, id]);
    }
    return {
      items: rows.reverse().map(({ name, senderEmoji, ...m }) => ({
        ...m, senderName: displayName({ name, emoji: senderEmoji })
      }))
    };
  },

  async message_heard(user, body) {
    await db.rows('UPDATE message_recipients SET heard = true WHERE message_id = $1 AND user_id = $2',
      [cleanId(body.id), user.id]);
  },

  async delete_message(user, body) {
    const id = cleanId(body.id);
    await db.rows('DELETE FROM message_recipients WHERE message_id = $1 AND user_id = $2', [id, user.id]);
    await db.rows(`DELETE FROM messages WHERE id = $1
      AND NOT EXISTS (SELECT 1 FROM message_recipients WHERE message_id = $1)`, [id]);
  }
};

async function call(method, token, body) {
  if (Object.hasOwn(open, method)) return open[method](body);
  if (!Object.hasOwn(authed, method)) fail(404, 'Bulunamadı');
  const user = await authenticate(token);
  if (!user) throw new ApiError(401, 'Oturum kapandı, tekrar giriş yap');
  return authed[method](user, body);
}

module.exports = { call, isValidInvite, authenticate, relatedUserIds, seen, ApiError };
