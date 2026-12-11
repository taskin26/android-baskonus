// Boş bir Postgres gerekir: DATABASE_URL=postgres://... npm test
const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const net = require('node:net');
const { spawn } = require('node:child_process');
const { once } = require('node:events');
const WebSocket = require('ws');
const { normalizePhone } = require('./auth');

const PORT = 18099;
const INVITE = 'test-davet';
const ADMIN = `0${5900000000 + Math.floor(Math.random() * 9e7)}`;
const FRAME = Buffer.alloc(164, 7);
let proc;
const mails = [];
let mailFails = false;
const mailServer = http.createServer(async (req, res) => {
  let body = '';
  for await (const chunk of req) body += chunk;
  if (!mailFails) mails.push(JSON.parse(body));
  res.end(mailFails ? 'hata' : 'ok');
});
let nextPhone = 5000000000 + Math.floor(Math.random() * 9e8);

// Google'ın giriş ve FCM uç noktalarının yerine
const { publicKey, privateKey } = require('node:crypto').generateKeyPairSync('rsa', { modulusLength: 2048 });
const pushes = [];
const googleServer = http.createServer(async (req, res) => {
  let body = '';
  for await (const chunk of req) body += chunk;
  if (req.url === '/token') {
    const jwt = new URLSearchParams(body).get('assertion').split('.');
    const ok = require('node:crypto').verify('RSA-SHA256', Buffer.from(`${jwt[0]}.${jwt[1]}`), publicKey,
      Buffer.from(jwt[2], 'base64url'));
    res.statusCode = ok ? 200 : 401;
    return res.end(JSON.stringify({ access_token: 'erisim', expires_in: 3600 }));
  }
  const message = JSON.parse(body).message;
  if (req.headers.authorization !== 'Bearer erisim' || !req.url.endsWith('/projects/deneme/messages:send')) {
    res.statusCode = 401;
    return res.end('{}');
  }
  if (message.token === 'olu-jeton') {
    res.statusCode = 404;
    return res.end('{}');
  }
  pushes.push(message);
  return res.end('{}');
});
const FCM_ACCOUNT = JSON.stringify({
  project_id: 'deneme', client_email: 'x@deneme.iam', token_uri: 'http://127.0.0.1:18096/token',
  private_key: privateKey.export({ type: 'pkcs8', format: 'pem' })
});

const turnServer = http.createServer((req, res) => res.end(JSON.stringify([
  { urls: 'turn:ornek', username: 'u', credential: req.url }
])));

test.before(async () => {
  await new Promise((r) => { turnServer.listen(18097, r); });
  await new Promise((r) => { mailServer.listen(18098, r); });
  await new Promise((r) => { googleServer.listen(18096, r); });
  proc = spawn(process.execPath, [`${__dirname}/index.js`], {
    env: { ...process.env, PORT, MAIL_URL: 'http://127.0.0.1:18098', MAIL_SECRET: 'gizli', TURN_URL: 'http://127.0.0.1:18097/liste', PUBLIC_URL: 'https://ornek', INVITE_CODE: INVITE, ADMIN_PHONE: ADMIN, ADMIN_RESET_CODE: 'yonetici-kodu-1', APK_BASE_URL: 'http://127.0.0.1:9/yok', FCM_SERVICE_ACCOUNT: FCM_ACCOUNT, FCM_BASE_URL: 'http://127.0.0.1:18096' }, stdio: ['ignore', 'pipe', 'inherit']
  });
  await once(proc.stdout, 'data');
});
test.after(() => {
  proc.kill();
  mailServer.close();
  turnServer.close();
  googleServer.close();
});

async function post(method, body = {}, token = '') {
  const res = await fetch(`http://127.0.0.1:${PORT}/api/${method}`, {
    method: 'POST', body: JSON.stringify(body), headers: { authorization: `Bearer ${token}` }
  });
  const binary = res.headers.get('content-type').includes('octet');
  return { status: res.status, body: binary ? Buffer.from(await res.arrayBuffer()) : await res.json() };
}

async function user(name, phone = `0${nextPhone++}`) {
  const { status, body } = await post('register', { invite: INVITE, phone, name, password: 'sifre1234' });
  assert.equal(status, 200);
  const u = { name, phone, token: body.token };
  u.api = async (method, data) => {
    const r = await post(method, data, u.token);
    assert.equal(r.status, 200, `${method}: ${r.body.error}`);
    return r.body;
  };
  u.id = (await u.api('state')).me.id;
  return u;
}

async function befriend(a, b) {
  await a.api('add_contact', { phone: b.phone });
  await b.api('accept_contact', { id: a.id });
}

async function connect(u) {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}/ws`);
  const inbox = [];
  let wake = () => {};
  ws.on('message', (d, bin) => {
    const m = bin ? { type: 'audio', d } : JSON.parse(d);
    if (m.type !== 'refresh') { inbox.push(m); wake(); }
  });
  ws.next = async (type) => {
    const limit = setTimeout(() => { inbox.push({ type: 'zaman aşımı' }); wake(); }, 7000);
    while (!inbox.length) await new Promise((r) => { wake = r; });
    clearTimeout(limit);
    const m = inbox.shift();
    assert.equal(m.type, type);
    return m;
  };
  ws.json = (o) => ws.send(JSON.stringify(o));
  await once(ws, 'open');
  ws.json({ type: 'auth', token: u.token, video: true });
  await ws.next('ready');
  return ws;
}
const talk = async (ws, kind, id, frames = 30) => {
  ws.json({ type: 'talk_start', kind, id });
  const granted = await ws.next('talk_granted');
  for (let i = 0; i < frames; i++) ws.send(FRAME);
  ws.json({ type: 'talk_stop' });
  return granted;
};
async function until(fn) {
  for (let i = 0; i < 60; i++) {
    const value = await fn();
    if (value) return value;
    await new Promise((r) => { setTimeout(r, 50); });
  }
  throw new Error('beklenen durum oluşmadı');
}

test('telefon biçimleri', () => {
  for (const p of ['0532 111 22 33', '5321112233', '+90 (532) 111-22-33', '00905321112233', '905321112233']) {
    assert.equal(normalizePhone(p), '+905321112233');
  }
  assert.equal(normalizePhone('+491701234567'), '+491701234567');
  assert.equal(normalizePhone('123'), null);
});

test('kayıt ve giriş kuralları', async () => {
  const a = await user('Ali');
  const reg = { phone: a.phone, name: 'Sahte', password: 'sifre1234' };
  assert.equal((await post('register', { ...reg, invite: 'yanlis' })).status, 403);
  assert.equal((await post('register', { ...reg, invite: INVITE })).status, 409);
  assert.equal((await post('state', {}, 'uydurma')).status, 401);
  assert.equal((await post('constructor', {}, a.token)).status, 404);
  const login = await post('login', { phone: a.phone, password: 'sifre1234' });
  assert.equal(login.status, 200);
  assert.equal((await post('state', {}, a.token)).status, 401); // eski oturum düştü
  for (let i = 0; i < 10; i++) {
    assert.equal((await post('login', { phone: a.phone, password: 'x' })).status, 401);
  }
  assert.equal((await post('login', { phone: a.phone, password: 'sifre1234' })).status, 429);
});

test('kişi isteği, engelleme ve gizlilik', async () => {
  const [a, b] = [await user('Ayşe'), await user('Burak')];
  assert.equal((await post('add_contact', { phone: '05990000001' }, a.token)).status, 404);
  await a.api('add_contact', { phone: b.phone });
  const pending = (await a.api('state')).contacts[0];
  assert.equal(pending.relation, 'outgoing');
  assert.equal(pending.name, pending.phone); // onaydan önce ad gizli
  assert.equal((await post('accept_contact', { id: b.id }, a.token)).status, 404); // kendi isteğini onaylayamaz
  await b.api('accept_contact', { id: a.id });
  assert.equal((await a.api('state')).contacts[0].name, 'Burak');

  await b.api('remove_contact', { id: a.id, block: true });
  assert.equal((await a.api('state')).contacts.length, 0);
  await a.api('add_contact', { phone: b.phone });
  assert.equal((await b.api('state')).contacts.length, 0); // engellenenin isteği ulaşmaz
});

test('kişisel davet', async () => {
  const a = await user('Ali');
  const invite = await a.api('create_invite', { phone: '0532 111 22 33' });
  assert.equal(invite.phone, '+905321112233');
  assert.equal((await a.api('create_invite')).code, invite.code);

  const reg = await post('register', {
    invite: invite.code, phone: `0${nextPhone++}`, name: 'Davetli', password: 'sifre1234'
  });
  assert.equal(reg.status, 200);
  const [contact] = (await a.api('state')).contacts;
  assert.deepEqual([contact.name, contact.relation], ['Davetli', 'accepted']);
  assert.equal((await post('state', {}, reg.body.token)).body.contacts[0].relation, 'accepted');

  const b = await user('Bora'); // zaten üye olan da daveti kullanabilir
  await b.api('use_invite', { code: invite.code });
  assert.equal((await b.api('state')).contacts[0].name, 'Ali');
  await a.api('remove_contact', { id: b.id, block: true });
  await b.api('use_invite', { code: invite.code }); // engel davetle aşılamaz
  assert.equal((await b.api('state')).contacts.length, 0);
  assert.equal((await a.api('state')).contacts.length, 1);
  assert.equal((await post('use_invite', { code: 'yok' }, b.token)).status, 404);

  const page = await fetch(`http://127.0.0.1:${PORT}/davet/${invite.code}`);
  assert.match(await page.text(), new RegExp(`intent://davet/${invite.code}#`));
  const apk = await fetch(`http://127.0.0.1:${PORT}/bas-konus.apk`); // GitHub yoksa yerel kopya
  assert.equal(Buffer.from(await apk.arrayBuffer()).toString('latin1', 0, 2), 'PK');
  const version = await (await fetch(`http://127.0.0.1:${PORT}/surum`)).json();
  assert.ok(version.versionCode >= 5);
  assert.ok(apk.headers.get('content-disposition').includes(version.versionName));
  const expired = await fetch(`http://127.0.0.1:${PORT}/davet/deneme`);
  assert.equal(expired.status, 404);
  assert.doesNotMatch(await expired.text(), /bas-konus\.apk|intent:/);
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/davet/${INVITE}`)).status, 200);
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/davet/%22%3E%3Cscript%3E`)).status, 404);
});

test('şifre yenileme', async () => {
  const [admin, a, b] = [await user('Yönetici', ADMIN), await user('Ali'), await user('Bora')];
  const password = 'yenisifre1';
  assert.equal((await post('forgot_password', { phone: a.phone })).status, 200);
  assert.equal((await post('forgot_password', { phone: '05990000002' })).status, 200); // kayıtsız: aynı cevap
  assert.equal((await b.api('state')).resetRequests.length, 0);
  assert.equal((await post('create_reset', { id: a.id }, b.token)).status, 403);
  assert.equal((await post('create_reset', { id: b.id }, admin.token)).status, 404); // istek yoksa kod yok
  const request = (await admin.api('state')).resetRequests.find((r) => r.id === a.id);
  assert.equal(request.name, 'Ali');

  const { code } = await admin.api('create_reset', { id: a.id });
  assert.match(await (await fetch(`http://127.0.0.1:${PORT}/sifre/${code}`)).text(), new RegExp(`intent://sifre/${code}#`));
  assert.equal((await post('reset_password', { code: '', password })).status, 403);
  assert.equal((await post('reset_password', { code, password })).status, 200);
  assert.equal((await post('reset_password', { code, password })).status, 403); // tek kullanımlık
  assert.equal((await post('state', {}, a.token)).status, 401); // eski oturum kapandı
  assert.equal((await post('login', { phone: a.phone, password: 'sifre1234' })).status, 401);
  assert.equal((await post('login', { phone: a.phone, password })).status, 200);

  assert.equal((await post('reset_password', { code: 'yonetici-kodu-1', password })).status, 200);
  assert.equal((await post('login', { phone: ADMIN, password })).status, 200);
});

test('e-postayla şifre yenileme', async () => {
  const a = await user('Ayşe');
  assert.equal((await post('set_email', { email: 'bozuk' }, a.token)).status, 400);
  await a.api('set_email', { email: ' Ayse@Ornek.com ' });
  assert.equal((await a.api('state')).me.email, 'ayse@ornek.com');
  await until(() => mails.length === 1);
  assert.equal((await post('forgot_password', { phone: a.phone })).status, 200);
  await until(() => mails.length === 2);
  assert.deepEqual([mails[1].to, mails[1].secret], ['ayse@ornek.com', 'gizli']);
  const code = /https:\/\/ornek\/sifre\/(\S+)/.exec(mails[1].text)[1];
  const reset = await until(async () => {
    const r = await post('reset_password', { code, password: 'yenisifre2' });
    return r.status === 200 && r;
  });
  a.token = reset.body.token;

  mailFails = true; // e-posta gitmezse yönetici görsün
  await post('forgot_password', { phone: a.phone });
  const admin = (await post('login', { phone: ADMIN, password: 'yenisifre1' })).body.token;
  await until(async () => (await post('state', {}, admin)).body.resetRequests.some((r) => r.id === a.id));
});

test('birebir canlı konuşma ve izinler', async () => {
  const [a, b, c] = [await user('Ali'), await user('Bora'), await user('Cem')];
  await befriend(a, b);
  const [wa, wb, wc] = [await connect(a), await connect(b), await connect(c)];
  assert.equal((await a.api('state')).contacts[0].presence, 'online');

  wc.json({ type: 'talk_start', kind: 'user', id: a.id });
  await wc.next('talk_denied'); // kişi değil

  wa.json({ type: 'talk_start', kind: 'user', id: b.id });
  assert.equal((await wa.next('talk_granted')).live, 1);
  const heard = await wb.next('hear_start');
  assert.deepEqual([heard.from, heard.kind, heard.id], ['Ali', 'user', a.id]);
  wb.json({ type: 'talk_start', kind: 'user', id: a.id });
  await wb.next('talk_denied'); // karşı taraf konuşuyor
  wa.send(FRAME);
  assert.deepEqual((await wb.next('audio')).d, FRAME);
  wa.json({ type: 'talk_stop' });
  await wb.next('hear_end');

  // Kısa dokunuş: başlat + hemen bırak, kanal kilitlenmemeli
  wa.json({ type: 'talk_start', kind: 'user', id: b.id });
  wa.json({ type: 'talk_stop' });
  await wb.next('hear_start');
  await wb.next('hear_end');
  assert.equal((await talk(wb, 'user', a.id, 0)).live, 1);
  assert.equal((await a.api('state')).messages.length + (await b.api('state')).messages.length, 0);
  for (const w of [wa, wb, wc]) w.close();
});

test('çevrimdışı ve meşgul kişiye ses kaydı bırakılır', async () => {
  const [a, b, c] = [await user('Ali'), await user('Bora'), await user('Cem')];
  await befriend(a, b);
  const wa = await connect(a);
  assert.deepEqual(await talk(wa, 'user', b.id), { type: 'talk_granted', live: 0, missed: 1 });
  const [msg] = await until(async () => {
    const m = (await b.api('state')).messages;
    return m.length && m;
  });
  assert.deepEqual([msg.senderName, msg.durationMs, msg.heard], ['Ali', 600, false]);
  assert.equal((await b.api('message_audio', { id: msg.id })).length, 30 * 164);
  assert.equal((await post('message_audio', { id: msg.id }, c.token)).status, 404); // başkası dinleyemez
  await b.api('message_heard', { id: msg.id });
  assert.equal((await b.api('state')).messages[0].heard, true);
  await b.api('delete_message', { id: msg.id });
  assert.equal((await b.api('state')).messages.length, 0);

  const wb = await connect(b);
  await b.api('update_profile', { status: 'busy' });
  assert.equal((await a.api('state')).contacts[0].presence, 'busy');
  assert.equal((await talk(wa, 'user', b.id)).missed, 1);
  await until(async () => (await b.api('state')).messages.length === 1);
  wa.close();
  wb.close();
});

test('son görülme ve yöneticiye telefon durumu', async () => {
  const token = (await post('login', { phone: ADMIN, password: 'yenisifre1' })).body.token;
  const admin = { token, api: async (m, d) => (await post(m, d, token)).body };
  admin.phone = ADMIN;
  admin.id = (await admin.api('state')).me.id;
  const [a, b] = [await user('Ayşe'), await user('Burak')];
  await befriend(admin, a);
  await befriend(b, a);
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}/ws`);
  await once(ws, 'open');
  ws.send(JSON.stringify({ type: 'auth', token: a.token, video: true,
    device: { version: '5.0.2', brand: 'Xiaomi<script>', battery: false } }));
  const seenBy = async (u) => (await u.api('state')).contacts.find((c) => c.id === a.id);
  await until(async () => (await seenBy(b)).presence === 'online');
  assert.equal((await seenBy(b)).lastSeen, undefined);
  ws.close();
  const off = await until(async () => {
    const c = await seenBy(b);
    return c.presence === 'offline' && c.lastSeen && c;
  });
  assert.ok(Math.abs(off.lastSeen - Date.now()) < 60000);
  assert.equal(off.device, undefined); // Yalnızca yönetici görür
  assert.equal((await seenBy(admin)).device, '5.0.2 · Xiaomiscript · pil kısıtlı');
  const never = await user('Hiç');
  await befriend(b, never);
  const c = (await b.api('state')).contacts.find((x) => x.id === never.id);
  assert.equal(c.lastSeen, undefined);
});

test('kişiye kendi verdiğim ad', async () => {
  const [a, b, c] = [await user('Ahmet'), await user('Emriye'), await user('Cem')];
  await a.api('add_contact', { phone: b.phone, nickname: '  Annem  ' });
  await b.api('accept_contact', { id: a.id });
  const mine = async () => (await a.api('state')).contacts.find((x) => x.id === b.id);
  assert.deepEqual([(await mine()).nickname, (await mine()).realName], ['Annem', 'Emriye']);
  assert.equal((await b.api('state')).contacts[0].nickname, null); // Karşı taraf görmez
  await a.api('set_nickname', { id: b.id, nickname: 'Anneciğim' });
  assert.equal((await mine()).nickname, 'Anneciğim');
  await a.api('set_nickname', { id: b.id, nickname: '' });
  assert.equal((await mine()).nickname, null);
  assert.equal((await post('set_nickname', { id: c.id, nickname: 'x' }, a.token)).status, 404);
  assert.equal((await post('set_nickname', { id: b.id, nickname: 'x'.repeat(41) }, a.token)).status, 400);
  const [wa, wb] = [await connect(a), await connect(b)];
  await talk(wb, 'user', a.id, 3);
  const heard = await wa.next('hear_start');
  assert.deepEqual([heard.fromId, heard.id], [b.id, b.id]);
  wa.close();
  wb.close();
});

test('profil resmi ve doğum günü', async () => {
  const [a, b, c] = [await user('Ayla'), await user('Bora'), await user('Can')];
  await befriend(a, b);
  const jpeg = Buffer.concat([Buffer.from([0xff, 0xd8]), Buffer.alloc(500, 7)]).toString('base64');
  await a.api('set_photo', { photo: jpeg });
  await a.api('update_profile', { birthday: '04-23' });
  const seen = (await b.api('state')).contacts.find((x) => x.id === a.id);
  assert.ok(seen.photo > 0);
  assert.equal(seen.birthday, '04-23');
  assert.equal((await a.api('state')).me.birthday, '04-23');
  assert.equal((await b.api('photo', { id: a.id })).photo, jpeg);
  assert.equal((await post('photo', { id: a.id }, c.token)).status, 404); // Tanımayan göremez
  assert.equal((await post('set_photo', { photo: Buffer.alloc(500).toString('base64') }, a.token)).status, 400);
  for (const bad of ['02-30', '13-01', '1-1']) {
    assert.equal((await post('update_profile', { birthday: bad }, a.token)).status, 400);
  }
  await a.api('set_photo', { photo: null });
  await a.api('update_profile', { birthday: '' });
  const after = (await b.api('state')).contacts.find((x) => x.id === a.id);
  assert.equal(after.photo, undefined);
  assert.equal(after.birthday, undefined);
});

test('gece sessiz saati', async () => {
  const [a, b] = [await user('Sena'), await user('Tuna')];
  await befriend(a, b);
  const [wa, wb] = [await connect(a), await connect(b)];
  wb.json({ type: 'quiet', on: true });
  await until(async () => (await a.api('state')).contacts[0].presence === 'busy');
  assert.equal((await talk(wa, 'user', b.id)).missed, 1);
  wa.json({ type: 'nudge', id: b.id });
  assert.match((await wa.next('notice')).text, /Sessiz/);
  wb.json({ type: 'quiet', on: false });
  await until(async () => (await a.api('state')).contacts[0].presence === 'online');
  wa.close();
  wb.close();
});

test('SOS', async () => {
  const [a, b, c, d] = [await user('Ali'), await user('Banu'), await user('Cenk'), await user('Deniz')];
  await befriend(a, b);
  await befriend(a, c);
  await befriend(a, d);
  const [wa, wb, wd] = [await connect(a), await connect(b), await connect(d)];
  wb.json({ type: 'quiet', on: true }); // Sessiz saat SOS'u durdurmaz
  wa.json({ type: 'sos', ids: [b.id, c.id], lat: 41.01, lon: 28.97, acc: 12.4 });
  const alarm = await wb.next('sos');
  assert.deepEqual([alarm.fromId, alarm.lat, alarm.lon, alarm.acc, alarm.phone], [a.id, 41.01, 28.97, 12, '+90' + a.phone.slice(1)]);
  assert.equal((await wa.next('sos_sent')).count, 2);
  // Seçilmeyen kişiye gitmez; çevrimdışı olanın Kaçırılan listesine düşer
  const missed = await until(async () => (await c.api('state')).messages.find((m) => m.emoji === '🆘'));
  assert.equal(missed.senderId, a.id);
  wa.json({ type: 'sos_location', lat: 41.02, lon: 28.98, acc: 5 });
  assert.equal((await wb.next('sos_location')).lat, 41.02);
  wb.json({ type: 'sos_seen', fromId: a.id });
  assert.equal((await wa.next('sos_seen')).fromId, b.id);
  // Sonradan bağlanan da alır
  const wc = await connect(c);
  assert.equal((await wc.next('sos')).lat, 41.02);
  wa.json({ type: 'sos_cancel' });
  await wb.next('sos_cancel');
  await wc.next('sos_cancel');
  assert.match((await wa.next('notice')).text, /iptal/);
  await until(async () => !(await c.api('state')).messages.some((m) => m.emoji === '🆘'));
  wd.json({ type: 'sos' }); // Kişi seçmezse herkese, ama Deniz'in tek kişisi Ali
  assert.equal((await wd.next('sos_sent')).count, 1);
  assert.equal((await wa.next('sos')).fromId, d.id);
  for (const w of [wa, wb, wc, wd]) w.close();
});

test('24 saatlik geçmiş ve konum', async () => {
  const [a, b, c] = [await user('Hale'), await user('İpek'), await user('Jale')];
  await befriend(a, b);
  const [wa, wb] = [await connect(a), await connect(b)];
  assert.equal((await talk(wa, 'user', b.id)).live, 1); // canlı duyuldu
  await wb.next('hear_start');
  await new Promise((r) => { setTimeout(r, 300); }); // konuşma bitsin
  wb.close();
  await until(async () => (await a.api('state')).contacts[0].presence === 'offline');
  await talk(wa, 'user', b.id); // kaçırıldı
  await until(async () => (await b.api('state')).messages.length === 1);
  wa.json({ type: 'location', kind: 'user', id: b.id, lat: 39.92, lon: 32.85, acc: 20 });
  assert.match((await wa.next('notice')).text, /Konum/);
  const history = await until(async () => {
    const h = await b.api('history', { kind: 'user', id: a.id });
    return h.items.length === 3 && h;
  });
  assert.deepEqual(history.items.map((m) => [m.senderId, m.lat ?? null]), [[a.id, null], [a.id, null], [a.id, 39.92]]);
  // Gönderen de kendi geçmişini görür ve dinleyebilir
  const own = await a.api('history', { kind: 'user', id: b.id });
  assert.equal(own.items.length, 3);
  assert.equal((await post('message_audio', { id: own.items[0].id }, a.token)).status, 200);
  // Kaçırılan listesinde canlı duyulan yok
  const missed = (await b.api('state')).messages;
  assert.deepEqual(missed.map((m) => m.emoji ?? 'ses'), ['📍', 'ses']);
  assert.equal(missed[0].lat, 39.92);
  // Üçüncü kişi göremez
  assert.equal((await c.api('history', { kind: 'user', id: a.id })).items.length, 0);
  assert.equal((await post('message_audio', { id: own.items[0].id }, c.token)).status, 404);
  wa.close();
});

test('kapalı telefonu Google ile uyandırma', async () => {
  const [a, b, c] = [await user('Kemal'), await user('Leyla'), await user('Mert')];
  await befriend(a, b);
  await befriend(a, c);
  assert.equal((await b.api('set_push_token', { token: 'leyla-jeton:1' })).enabled, true);
  await c.api('set_push_token', { token: 'olu-jeton' });
  assert.equal((await post('set_push_token', { token: 'boşluk var' }, b.token)).status, 400);
  const wa = await connect(a);
  const wakes = (reason) => pushes.filter((m) => m.data.reason === reason);
  // Konuşma: kapalı olan uyandırılır, ses kaçırılanlara düşer
  await talk(wa, 'user', b.id);
  await until(async () => wakes('talk').length === 1);
  assert.deepEqual([wakes('talk')[0].token, wakes('talk')[0].android.priority], ['leyla-jeton:1', 'HIGH']);
  // Uygulaması silinmiş telefonun jetonu unutulur
  await talk(wa, 'user', c.id);
  await new Promise((r) => { setTimeout(r, 300); });
  wa.json({ type: 'nudge', id: c.id });
  assert.match((await wa.next('notice')).text, /Çevrimdışı, dürtülemedi/);
  // Görüntülü arama: kapalı telefon uyanıp bağlanınca çalar
  wa.json({ type: 'call_start', id: b.id });
  await wa.next('call_ringing');
  await until(async () => wakes('call').length === 1);
  const wb = await connect(b);
  const incoming = await wb.next('call_incoming');
  assert.equal(incoming.id, a.id);
  wb.json({ type: 'call_end', callId: incoming.callId });
  await wa.next('call_ended');
  // Aynı telefona başka hesapla girilirse eski hesap uyandırılmaz; çıkış yapınca da silinir
  await c.api('set_push_token', { token: 'leyla-jeton:1' });
  wb.close();
  await until(async () => (await a.api('state')).contacts.find((x) => x.id === b.id).presence === 'offline');
  const before = pushes.length;
  await talk(wa, 'user', b.id);
  await new Promise((r) => { setTimeout(r, 300); });
  assert.equal(pushes.length, before);
  await c.api('logout');
  wa.close();
});

test('grup konuşması', async () => {
  const [a, b, c, d] = [await user('Ali'), await user('Bora'), await user('Cem'), await user('Derya')];
  await befriend(a, b);
  await befriend(a, c);
  assert.equal((await post('create_group', { name: 'Ekip', members: [d.id] }, a.token)).status, 400);
  const { id } = await a.api('create_group', { name: 'Ekip', members: [b.id, c.id] });
  const [wa, wb, wd] = [await connect(a), await connect(b), await connect(d)];
  wd.json({ type: 'talk_start', kind: 'group', id });
  await wd.next('talk_denied'); // üye değil
  assert.deepEqual(await talk(wb, 'group', id), { type: 'talk_granted', live: 1, missed: 1 });
  assert.equal((await wa.next('hear_start')).name, 'Ekip');
  const [msg] = await until(async () => {
    const m = (await c.api('state')).messages;
    return m.length && m;
  });
  assert.deepEqual([msg.senderName, msg.groupName], ['Bora', 'Ekip']);
  await c.api('leave_group', { groupId: id });
  assert.equal((await a.api('state')).groups[0].members.length, 2);
  for (const w of [wa, wb, wd]) w.close();
});

test('emoji, dürtme, kod adı ve haftanın gevezesi', async () => {
  const [a, b, c] = [await user('Ali'), await user('Bora'), await user('Cem')];
  await befriend(a, b);
  await befriend(a, c);
  assert.equal((await post('update_profile', { emoji: '<b>' }, a.token)).status, 400);
  await a.api('update_profile', { emoji: '🦅' });
  assert.equal((await b.api('state')).contacts[0].name, '🦅 Ali');
  const { id } = await a.api('create_group', { name: 'Ekip', members: [b.id, c.id] });
  const [wa, wb] = [await connect(a), await connect(b)];

  wa.json({ type: 'emoji', kind: 'group', id, emoji: '👍🏽' });
  const got = await wb.next('emoji');
  assert.deepEqual([got.from, got.kind, got.id, got.emoji], ['🦅 Ali', 'group', id, '👍🏽']);
  const [missed] = await until(async () => {
    const m = (await c.api('state')).messages;
    return m.length && m;
  });
  assert.deepEqual([missed.emoji, missed.senderName, missed.groupName], ['👍🏽', '🦅 Ali', 'Ekip']);
  wa.json({ type: 'emoji', kind: 'group', id, emoji: 'merhaba' }); // emoji değil, yok sayılır

  wa.json({ type: 'nudge', id: b.id });
  assert.equal((await wb.next('nudge')).id, a.id);
  assert.match((await wa.next('notice')).text, /Dürttün/);
  wa.json({ type: 'nudge', id: b.id });
  assert.match((await wa.next('notice')).text, /bekle/);
  wb.json({ type: 'nudge', id: c.id });
  await wb.next('notice'); // kişi değil

  await talk(wb, 'group', id, 50);
  const top = await until(async () => (await a.api('state')).groups[0].topTalker);
  assert.deepEqual(top, { id: b.id, ms: 1000 });
  wa.close();
  wb.close();
});

test('görüntülü arama', async () => {
  const [a, b, c] = [await user('Ali'), await user('Bora'), await user('Cem')];
  await befriend(a, b);
  await befriend(a, c);
  const wa = await connect(a);
  wa.json({ type: 'call_start', id: b.id });
  assert.match((await wa.next('call_ended')).reason, /Çevrimdışı/);
  await until(async () => (await b.api('state')).messages[0]?.emoji === '📹');

  let wb = await connect(b);
  const wc = await connect(c);
  wc.json({ type: 'call_start', id: b.id });
  assert.match((await wc.next('call_ended')).reason, /arayamazsın/); // kişi değil
  wa.json({ type: 'call_start', id: b.id });
  const { callId } = await wa.next('call_ringing');
  assert.deepEqual(await wb.next('call_incoming'), { type: 'call_incoming', callId, id: a.id, from: 'Ali' });
  wc.json({ type: 'call_start', id: a.id });
  assert.match((await wc.next('call_ended')).reason, /Başka/);
  wa.json({ type: 'call_signal', callId, data: { sdp: 'erken' } }); // kabulden önce iletilmez
  wc.json({ type: 'call_accept', callId }); // başkası kabul edemez
  wb.json({ type: 'call_accept', callId });
  assert.deepEqual((await wb.next('call_accepted')).iceServers,
    [{ urls: ['turn:ornek'], username: 'u', credential: '/liste' }]);
  await wa.next('call_accepted');
  wa.json({ type: 'call_signal', callId, data: { sdp: 'x'.repeat(9000) } });
  assert.equal((await wb.next('call_signal')).data.sdp.length, 9000);
  wc.json({ type: 'talk_start', kind: 'user', id: a.id });
  assert.equal((await wc.next('talk_granted')).missed, 1); // görüşmedekine ses kaydı kalır
  wc.json({ type: 'talk_stop' });

  wb.terminate(); // ağ değişimi görüşmeyi bitirmez
  wb = await connect(b);
  wb.json({ type: 'call_signal', callId, data: { ok: 1 } });
  assert.equal((await wa.next('call_signal')).data.ok, 1);
  wb.json({ type: 'call_end', callId });
  assert.match((await wa.next('call_ended')).reason, /bitti/);

  wa.json({ type: 'call_start', id: b.id });
  const second = await wb.next('call_incoming');
  await wa.next('call_ringing');
  wb.json({ type: 'call_end', callId: second.callId });
  assert.match((await wa.next('call_ended')).reason, /reddetti/);

  // Aranan ağ değiştirirse arama yeni bağlantıda yeniden çalar
  wa.json({ type: 'call_start', id: b.id });
  const third = await wb.next('call_incoming');
  await wa.next('call_ringing');
  const wb2 = await connect(b);
  assert.deepEqual(await wb2.next('call_incoming'), third);
  wb2.json({ type: 'call_alerting', callId: third.callId });
  await wa.next('call_alerting');
  const wa2 = await connect(a); // arayan koparsa arama biter
  assert.match((await wb2.next('call_ended')).reason, /iptal/);
  wa2.close();
  wb2.close();
  for (const w of [wa, wb, wc]) w.close();
});

test('yarıda kopan dinleyiciye kayıt kalır, hesap silinir', async () => {
  const [a, b] = [await user('Ali'), await user('Bora')];
  await befriend(a, b);
  const [wa, wb] = [await connect(a), await connect(b)];
  wa.json({ type: 'talk_start', kind: 'user', id: b.id });
  await wa.next('talk_granted');
  for (let i = 0; i < 30; i++) wa.send(FRAME);
  wb.terminate();
  await until(async () => (await a.api('state')).contacts[0].presence === 'offline');
  wa.json({ type: 'talk_stop' });
  await until(async () => (await b.api('state')).messages.length === 1);

  assert.equal((await post('delete_account', { password: 'yanlis' }, a.token)).status, 403);
  await a.api('delete_account', { password: 'sifre1234' });
  await wa.next('auth_failed');
  const state = await b.api('state');
  assert.equal(state.contacts.length + state.messages.length, 0);
});

test('sessiz konuşmacı kesilir, bozuk paket sunucuyu çökertmez', async () => {
  const [a, b] = [await user('Ali'), await user('Bora')];
  await befriend(a, b);
  const wa = await connect(a);
  wa.json({ type: 'talk_start', kind: 'user', id: b.id });
  await wa.next('talk_granted');
  await wa.next('talk_ended');
  wa.close();

  const s = net.connect(PORT, '127.0.0.1');
  s.on('error', () => {});
  s.write('GET /ws HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n' +
    'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n');
  await once(s, 'data');
  s.write(Buffer.from([0xff, 0xff, 0xff, 0xff]));
  await once(s, 'close');
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/`)).status, 200);
});
