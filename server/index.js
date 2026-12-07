const http = require('http');
const WebSocket = require('ws');

const PORT = process.env.PORT || 8080;
const MAX_MESSAGE_BYTES = 16 * 1024;
const MAX_BACKLOG_BYTES = 128 * 1024; // ~4 sn ses; yavaş istemci sunucu belleğini doldurmasın
const FLOOR_SILENCE_MS = 4000; // Söz hakkı alıp ses göndermeyen istemci kanalı kilitlemesin

// Tarayıcıdan açılınca sunucunun çalıştığı görülebilsin
const server = http.createServer((req, res) => {
  res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('PTT sunucusu çalışıyor\n');
});
const wss = new WebSocket.Server({ server, maxPayload: MAX_MESSAGE_BYTES });

// roomId -> { clients: Set<WebSocket>, speaker: WebSocket | null, lastAudioAt: number }
const rooms = new Map();

function sendJson(ws, payload) {
  if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(payload));
}

function broadcastJson(room, payload, excludeSocket) {
  for (const client of room.clients) {
    if (client !== excludeSocket) sendJson(client, payload);
  }
}

function releaseFloor(room, ws) {
  if (room.speaker !== ws) return;
  room.speaker = null;
  broadcastJson(room, { type: 'speaker_changed', speakerId: null }, ws);
}

function leaveRoom(ws) {
  const room = rooms.get(ws.roomId);
  if (!room) return;
  room.clients.delete(ws);
  releaseFloor(room, ws);
  if (room.clients.size === 0) rooms.delete(ws.roomId);
  ws.roomId = null;
}

function joinRoom(ws, message) {
  leaveRoom(ws);
  ws.roomId = String(message.roomId || 'default').trim().slice(0, 64);
  ws.userId = String(message.userId || 'anon').trim().slice(0, 64);
  if (!rooms.has(ws.roomId)) {
    rooms.set(ws.roomId, { clients: new Set(), speaker: null, lastAudioAt: 0 });
  }
  const room = rooms.get(ws.roomId);
  room.clients.add(ws);
  sendJson(ws, {
    type: 'joined',
    roomId: ws.roomId,
    speakerId: room.speaker ? room.speaker.userId : null
  });
}

function requestFloor(room, ws) {
  if (room.speaker && room.speaker !== ws) {
    sendJson(ws, { type: 'floor_denied', speakerId: room.speaker.userId });
    return;
  }
  room.speaker = ws;
  room.lastAudioAt = Date.now();
  sendJson(ws, { type: 'floor_granted' });
  broadcastJson(room, { type: 'speaker_changed', speakerId: ws.userId }, ws);
}

function relayAudio(room, ws, data) {
  // Yalnızca söz hakkı (floor) sahibinin sesi aktarılır
  if (room.speaker !== ws) return;
  room.lastAudioAt = Date.now();
  for (const client of room.clients) {
    if (client !== ws && client.readyState === WebSocket.OPEN &&
        client.bufferedAmount < MAX_BACKLOG_BYTES) {
      client.send(data, { binary: true });
    }
  }
}

wss.on('connection', (ws) => {
  ws.roomId = null;
  ws.userId = null;
  ws.isAlive = true;

  ws.on('pong', () => { ws.isAlive = true; });
  // Dinleyici olmazsa tek bir bozuk paket bütün sunucuyu çökertir
  ws.on('error', (err) => console.warn('Soket hatası:', err.message));
  ws.on('close', () => leaveRoom(ws));

  ws.on('message', (data, isBinary) => {
    const room = rooms.get(ws.roomId);
    if (isBinary) {
      if (room) relayAudio(room, ws, data);
      return;
    }
    let message;
    try {
      message = JSON.parse(data.toString('utf8'));
    } catch {
      return;
    }
    if (!message) return;
    if (message.type === 'join') joinRoom(ws, message);
    else if (room && message.type === 'floor_request') requestFloor(room, ws);
    else if (room && message.type === 'floor_release') releaseFloor(room, ws);
  });
});

// Kopuk bağlantıları temizle
setInterval(() => {
  for (const ws of wss.clients) {
    if (!ws.isAlive) {
      ws.terminate();
      continue;
    }
    ws.isAlive = false;
    ws.ping();
  }
}, 15000);

// Ses göndermeyen konuşmacının söz hakkını al
setInterval(() => {
  for (const room of rooms.values()) {
    const { speaker } = room;
    if (speaker && Date.now() - room.lastAudioAt > FLOOR_SILENCE_MS) {
      releaseFloor(room, speaker);
      sendJson(speaker, { type: 'floor_revoked' });
    }
  }
}, 1000);

server.listen(PORT, () => console.log(`PTT Relay Server listening on port ${PORT}`));
