/**
 * Birebir görüntülü arama. Görüntü ve ses buradan geçmez; sunucu yalnızca telefonları buluşturur.
 * İstemciden: call_start {id}, call_alerting {callId} (telefon gerçekten çalıyor), call_accept, call_end {callId}, call_signal {callId, data}
 * Sunucudan:  call_ringing {callId}, call_alerting {callId}, call_incoming {callId, id, from},
 *             call_accepted {callId, iceServers}, call_signal {callId, data}, call_ended {callId, reason}
 */
const crypto = require('node:crypto');
const { Limiter } = require('./auth');
const { displayName } = require('./emoji');

const RING_MS = 45 * 1000;
const RECONNECT_MS = 25 * 1000;
const STUN = [{ urls: ['stun:stun.cloudflare.com:3478'] }];
const TURN_CACHE_MS = 60 * 60 * 1000;

const callLimit = new Limiter(20, 10 * 60 * 1000);
const calls = new Map(); // userId -> call

let turn = { servers: STUN, until: 0 };

/** Telefonlar birbirini doğrudan göremezse kullanılan aktarma sunucularının bilgileri. */
async function iceServers() {
  // Hazır liste veren adres, ör. https://ADIN.metered.live/api/v1/turn/credentials?apiKey=...
  const url = process.env.TURN_URL?.trim();
  if (!url || turn.until > Date.now()) return turn.servers;
  try {
    const res = await fetch(url, { signal: AbortSignal.timeout(5000) });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const list = await res.json();
    if (!Array.isArray(list) || !list.length) throw new Error('beklenmeyen cevap');
    const servers = list.map(({ urls, username, credential }) => ({ urls: [urls].flat(), username, credential }));
    turn = { servers, until: Date.now() + TURN_CACHE_MS };
  } catch (err) {
    console.warn('TURN bilgisi alınamadı:', err.message);
    turn = { servers: turn.until ? turn.servers : STUN, until: Date.now() + 60 * 1000 };
  }
  return turn.servers;
}

/** [find] kullanıcı kimliğinden soketi bulur, [send] JSON yollar, [missed] cevapsız aramayı kaydeder. */
module.exports = ({ find, send, missed, wake = () => false }) => {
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
      const asleep = !peer && wake(calleeId);
      if (!asleep && (!peer || peer.user.status !== 'available')) {
        missed(me, calleeId);
        return refuse(peer ? 'Şu an meşgul, aradığını görecek' : 'Çevrimdışı, aradığını görecek');
      }
      if (peer && !peer.video) return refuse('Önce uygulamasını güncellemesi gerekiyor');
      if (calls.has(calleeId)) return refuse('Başka bir görüşmede');

      const call = { id: crypto.randomUUID(), caller: me, callee: calleeId, active: false };
      call.timer = setTimeout(() => unanswered(call, 'Cevap yok'), RING_MS);
      calls.set(me, call);
      calls.set(calleeId, call);
      send(ws, { type: 'call_ringing', callId: call.id });
      call.invite = { type: 'call_incoming', callId: call.id, id: me, from: displayName(ws.user) };
      return peer ? send(peer, call.invite) : undefined; // Uyandırılan telefon bağlanınca gönderilir
    },

    /** Aranan telefon çalmaya başladı. */
    alerting(ws, callId) {
      const call = calls.get(ws.user.id);
      if (call?.id === callId && call.callee === ws.user.id) tell(call.caller, { type: 'call_alerting', callId });
    },

    /**
     * Telefon (yeniden) bağlandı. Ağ değişince sunucu eski, ölü bağlantıyı bir süre canlı sanır ve arama
     * oraya gider; bu yüzden çalan arama yeni bağlantıya tekrar gönderilir.
     */
    connected(userId) {
      const call = calls.get(userId);
      if (!call || call.active) return;
      if (call.callee === userId) tell(userId, call.invite);
      else unanswered(call, 'Arama iptal edildi', userId); // Arayanın ekranı bağlantı kopunca kapanır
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
        // Aranan, çalma süresi dolmadan yeniden bağlanabilir
        if (call.caller === userId) unanswered(call, 'Arama iptal edildi');
        return;
      }
      clearTimeout(call.lostTimer);
      call.lostTimer = setTimeout(() => { if (!find(userId)) end(call, 'Bağlantı koptu'); }, RECONNECT_MS);
    }
  };
};
