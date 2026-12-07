/**
 * E-posta gönderimi. Render ücretsiz planda SMTP kapalı olduğu için uygulama sahibinin Google
 * hesabındaki küçük bir Apps Script'e (mail-gonderici.gs) HTTPS ile istek atılır.
 */
const url = process.env.MAIL_URL?.trim();
const secret = process.env.MAIL_SECRET?.trim();

module.exports = {
  enabled: Boolean(url && secret),

  async send(to, subject, text) {
    const res = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ secret, to, subject, text }),
      signal: AbortSignal.timeout(30000)
    });
    const answer = (await res.text()).trim();
    if (!res.ok || answer !== 'ok') throw new Error(`E-posta gönderilemedi: HTTP ${res.status} ${answer.slice(0, 100)}`);
  }
};
