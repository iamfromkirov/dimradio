# DIMRADIO

Интернет-радио для Android 8.0 и новее.

## Сборка
1. Загрузите всё содержимое этой папки в репозиторий GitHub (включая скрытую `.github`).
2. Вкладка Actions → Build APK → дождитесь зелёной галочки.
3. Скачайте артефакт DIMRADIO, внутри `DIMRADIO.apk`.

## Подпись
Без секретов собирается debug-APK; у каждой сборки будет новый ключ,
поэтому перед обновлением придётся удалить старую версию.
Для постоянной подписи задайте в Settings → Secrets and variables → Actions:
`KEYSTORE_FILE` (файл .jks в base64: `base64 -w0 release.jks`),
`KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## Плейлист
Адрес задан в `app/src/main/java/ru/dimradio/Playlist.java`.
