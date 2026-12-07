const test = require('node:test');
const assert = require('node:assert');
const net = require('node:net');
const { spawn } = require('node:child_process');
const { once } = require('node:events');
const WebSocket = require('ws');

const PORT = 18099;
let proc;

test.before(async () => {
  proc = spawn(process.execPath, [`${__dirname}/index.js`], { env: { ...process.env, PORT } });
  await once(proc.stdout, 'data');
});
test.after(() => proc.kill());

async function client(userId, roomId) {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}`);
  const inbox = [];
  let wake = () => {};
  ws.on('message', (d, bin) => { inbox.push(bin ? d : JSON.parse(d)); wake(); });
  ws.next = async () => {
    while (!inbox.length) await new Promise((r) => { wake = r; });
    return inbox.shift();
  };
  ws.json = (o) => ws.send(JSON.stringify(o));
  await once(ws, 'open');
  ws.json({ type: 'join', roomId, userId });
  assert.equal((await ws.next()).type, 'joined');
  return ws;
}

test('söz hakkı, ses aktarımı ve bırakma', async () => {
  const a = await client('A', 'r1');
  const b = await client('B', 'r1');
  a.json({ type: 'floor_request' });
  assert.equal((await a.next()).type, 'floor_granted');
  assert.equal((await b.next()).speakerId, 'A');
  b.json({ type: 'floor_request' });
  assert.deepEqual(await b.next(), { type: 'floor_denied', speakerId: 'A' });
  b.send(Buffer.alloc(640, 9)); // söz hakkı yok, aktarılmamalı
  a.send(Buffer.alloc(640, 7));
  assert.deepEqual(await b.next(), Buffer.alloc(640, 7));
  a.json({ type: 'floor_release' });
  assert.equal((await b.next()).speakerId, null);
  b.json({ type: 'floor_request' });
  assert.equal((await b.next()).type, 'floor_granted');
  assert.equal((await a.next()).speakerId, 'B'); // B'nin izinsiz sesi A'ya gelmedi
  b.terminate();
  assert.equal((await a.next()).speakerId, null);
  a.close();
});

test('sessiz konuşmacının söz hakkı alınır', async () => {
  const a = await client('A', 'r2');
  a.json({ type: 'floor_request' });
  assert.equal((await a.next()).type, 'floor_granted');
  assert.equal((await a.next()).type, 'floor_revoked');
  a.close();
});

test('bozuk paket sunucuyu çökertmez', async () => {
  const s = net.connect(PORT, '127.0.0.1');
  s.on('error', () => {});
  s.write('GET / HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n' +
    'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n');
  await once(s, 'data');
  s.write(Buffer.from([0xff, 0xff, 0xff, 0xff]));
  await once(s, 'close');
  const a = await client('A', 'r3');
  a.close();
  assert.equal(proc.exitCode, null);
});
