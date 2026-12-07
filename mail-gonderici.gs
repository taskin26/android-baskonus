// Bas Konuş sunucusunun şifre yenileme e-postalarını kendi Gmail hesabından gönderir.
// Kurulum: script.google.com > Yeni proje > bu kodu yapıştır > SECRET'ı değiştir >
// Dağıt > Yeni dağıtım > Web uygulaması > Yürüten: Ben, Erişim: Herkes.
// Çıkan adresi Render'da MAIL_URL, aynı gizli değeri MAIL_SECRET olarak kaydet.
const SECRET = 'BURAYA-GIZLI-DEGER';

function doPost(e) {
  const data = JSON.parse(e.postData.contents);
  if (SECRET.length < 20 || data.secret !== SECRET) return ContentService.createTextOutput('yetkisiz');
  MailApp.sendEmail({ to: data.to, subject: data.subject, body: data.text, name: 'Bas Konuş' });
  return ContentService.createTextOutput('ok');
}

// Google izin penceresini açmak için bir kez elle çalıştır.
function izinVer() {
  MailApp.getRemainingDailyQuota();
}
