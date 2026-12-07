const steps = (code) => `  <p>Telsiz gibi konuşmaya davet edildin. Uygulama Android telefonlarda çalışır.</p>
  <h2>1. Uygulamayı indir ve kur</h2>
  <a class="main" id="download" href="/bas-konus.apk">İndir</a>
  <small>Telefon sorarsa bu kaynaktan yüklemeye izin ver.</small>
  <h2>2. Daveti uygulamada aç</h2>
  <a class="second" href="intent://davet/${code}#Intent;scheme=baskonus;package=io.github.taskin26.baskonus;end">Daveti aç</a>
  <small>Kod yazman gerekmez. Numaranla kayıt ol, yeter.</small>
<script>
  // Kurulumdan sonra uygulama doğrudan açılırsa daveti panodan alır
  document.getElementById('download').addEventListener('click', () => {
    if (navigator.clipboard) navigator.clipboard.writeText(location.origin + location.pathname).catch(() => {});
  });
</script>`;

/** Geçersiz davette [code] null olur. Değilse yalnızca harf, rakam ve tire içerir (yol deseni index.js içinde denetlenir). */
module.exports = (code) => `<!DOCTYPE html>
<html lang="tr">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta property="og:title" content="Bas Konuş daveti">
<meta property="og:description" content="Telsiz gibi konuşmak için uygulamayı indir.">
<title>Bas Konuş daveti</title>
<style>
  :root { color-scheme: light dark; }
  body { margin: 0; padding: 32px 24px; font: 18px/1.5 system-ui, sans-serif; background: #f6faf8; color: #10201c; }
  main { max-width: 420px; margin: auto; }
  h1 { color: #0b5d4e; margin: 0 0 8px; }
  h2 { font-size: 18px; margin: 32px 0 8px; }
  p { margin: 0 0 12px; }
  a { display: block; padding: 16px; border-radius: 28px; text-align: center; text-decoration: none; font-weight: 600; }
  .main { background: #0b5d4e; color: #fff; }
  .second { border: 2px solid #0b5d4e; color: #0b5d4e; }
  small { display: block; margin-top: 8px; }
  @media (prefers-color-scheme: dark) {
    body { background: #0f1513; color: #e0ebe7; }
    h1 { color: #7fd6c2; }
    .second { border-color: #7fd6c2; color: #7fd6c2; }
  }
</style>
</head>
<body>
<main>
  <h1>Bas Konuş</h1>
${code ? steps(code) : '  <p>Bu davetin süresi dolmuş veya bağlantı yanlış. Seni davet eden kişiden yeni bir bağlantı iste.</p>'}
</main>
</body>
</html>
`;
