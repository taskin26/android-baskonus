# Bas Konuş

Telefon numarasıyla üye olunan, Wi-Fi ve mobil veriyle çalışan bas-konuş (telsiz) uygulaması.

- `app/`: Android uygulaması (Kotlin, Compose)
- `server/`: Sunucu (Node.js, Postgres)
- `render.yaml`: Render kurulum ayarları

## Sunucuyu kurma

1. [neon.com](https://neon.com) üzerinde ücretsiz bir veritabanı aç, bağlantı adresini kopyala (`postgresql://...`).
2. [Render'da kur](https://render.com/deploy?repo=https://github.com/taskin26/android-baskonus).
   `DATABASE_URL` alanına Neon adresini, `INVITE_CODE` alanına tahmin edilmesi zor bir davet kodu yaz.
3. Adres `https://baskonus-taskin26.onrender.com` değilse `gradle.properties` içindeki `serverUrl` değerini
   değiştirip uygulamayı yeniden derle.

## Test

    cd server && npm ci && DATABASE_URL=postgres://... npm test
    gradle :app:testReleaseUnitTest
