/**
 * Birebir görüntülü arama. Görüntü ve ses buradan geçmez; sunucu yalnızca telefonları buluşturur.
 * İstemciden: call_start {id}, call_accept, call_end {callId}, call_signal {callId, data}
 * Sunucudan:  call_ringing {callId}, call_incoming {callId, id, from},
 *             call_accepted {callId, iceServers}, call_signal {callId, data}, call_ended {callId, reason}
 */
const crypto = require('node:crypto');
const { Limiter } = require('./auth');
const { displayName } = require('./emoji');

const RING_MS = 45 * 1000;
const RECONNECT_MS = 25 * 1000;
const STUN = [{ urls: ['stun:stun.cloudflare.com:3478'] }];
const TURN_TTL_S = 24 * 60 * 60;

const callLimit = new Limiter(20, 10 * 60 * 1000);
const calls = new Map(); // userId -> call

let turn = { servers: STUN, until: 0 };

/** Telefonlar birbirini doğrudan göremezse kullanılan Cloudflare aktarma sunucusunun geçici bilgileri. */
async function iceServers() {
  const key = process.env.TURN_KEY_ID?.trim();
  const token = process.env.TURN_API_TOKEN?.trim();
  if (!key || !token || turn.until > Date.now()) return turn.servers;
  try {
    const base = process.env.TURN_API_URL || 'https://rtc.live.cloudflare.com';
    const res = await fetch(`${base}/v1/turn/keys/${encodeURIComponent(key)}/credentials/generate-ice-servers`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ ttl: TURN_TTL_S }),
      signal: AbortSignal.timeout(5000)
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const servers = [(await res.json()).iceServers].flat()
      .map((s) => ({ ...s, urls: [s.urls].flat() }));
    turn = { servers, until: Date.now() + TURN_TTL_S * 500 }; // Yarı sürede yenilenir
  } catch (err) {
    console.warn('TURN bilgisi alınamadı:', err.message);
    turn = { servers: turn.until ? turn.servers : STUN, until: Date.now() + 60 * 1000 };
  }
  return turn.servers;
}

/** [find] kullanıcı kimliğinden soketi bulur, [send] JSON yollar, [missed] cevapsız aramayı kaydeder. */
module.exports = ({ find, send, missed }) => {
  const tell = (userId, payload) => {
    const ws = find(userId);
    if (ws) send(ws, payload);
  };
  const other = (call, userId) => (call.caller === userId ? call.callee : call.caller);

  function end(call, reason, by) {
    if (call.ended) return;
    call.ended = true;
    clearTimeout(call.timer);
    clearTimeout(call.lostTimer);
    for (const userId of [call.caller, call.callee]) {
      if (calls.get(userId) === call) calls.delete(userId);
      if (userId !== by) tell(userId, { type: 'call_ended', callId: call.id, reason });
    }
  }

  function unanswered(call, reason, by) {
    end(call, reason, by);
    missed(call.caller, call.callee);
  }

  return {
    inCall: (userId) => calls.has(userId),

    start(ws, calleeId, allowed) {
      const me = ws.user.id;
      const refuse = (reason) => send(ws, { type: 'call_ended', callId: null, reason });
      if (!allowed) return refuse('Bu kişiyi arayamazsın');
      if (calls.has(me)) return refuse('Zaten görüşmedesin');
      if (callLimit.blocked(me)) return refuse('Çok fazla arama yaptın, biraz bekle');
      callLimit.add(me);
      const peer = find(calleeId);
      if (!peer || peer.user.status !== 'available') {
        missed(me, calleeId);
        return refuse(peer ? 'Şu an meşgul, aradığını görecek' : 'Çevrimdışı, aradığını görecek');
      }
      if (!peer.video) return refuse('Önce uygulamasını güncellemesi gerekiyor');
      if (calls.has(calleeId)) return refuse('Başka bir görüşmede');

      const call = { id: crypto.randomUUID(), caller: me, callee: calleeId, active: false };
      call.timer = setTimeout(() => unanswered(call, 'Cevap yok'), RING_MS);
      calls.set(me, call);
      calls.set(calleeId, call);
      send(ws, { type: 'call_ringing', callId: call.id });
      return send(peer, { type: 'call_incoming', callId: call.id, id: me, from: displayName(ws.user) });
    },

    async accept(ws, callId) {
      const call = calls.get(ws.user.id);
      if (!call || call.id !== callId || call.callee !== ws.user.id || call.active) return;
      call.active = true;
      clearTimeout(call.timer);
      const servers = await iceServers();
      if (call.ended) return;
      for (const userId of [call.caller, call.callee]) {
        tell(userId, { type: 'call_accepted', callId, iceServers: servers });
      }
    },

    /** Reddetme, vazgeçme ve kapatma. */
    hangUp(ws, callId) {
      const me = ws.user.id;
      const call = calls.get(me);
      // Arayan, kimliği henüz öğrenmeden vazgeçmiş olabilir
      if (!call || (callId && call.id !== callId)) return;
      if (call.active) end(call, 'Görüşme bitti', me);
      else if (me === call.caller) unanswered(call, 'Arama iptal edildi', me);
      else end(call, 'Aramayı reddetti', me);
    },

    signal(ws, { callId, data }) {
      const call = calls.get(ws.user.id);
      if (!call?.active || call.id !== callId || !data || typeof data !== 'object') return;
      tell(other(call, ws.user.id), { type: 'call_signal', callId, data });
    },

    /** Ağ değişimi görüşmeyi bitirmesin: süren görüşmede kısa süre beklenir. */
    disconnected(userId) {
      const call = calls.get(userId);
      if (!call) return;
      if (!call.active) {
        unanswered(call, 'Bağlantı koptu');
        return;
      }
      clearTimeout(call.lostTimer);
      call.lostTimer = setTimeout(() => { if (!find(userId)) end(call, 'Bağlantı koptu'); }, RECONNECT_MS);
    }
  };
};
