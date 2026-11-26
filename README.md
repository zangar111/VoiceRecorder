# Диктофон (VoiceRecorder)

Приложение-диктофон с расшифровкой речи и кратким пересказом записи.

- `app/` — Android-приложение (Java, Android Studio). Распознавание речи офлайн через Vosk, пересказ через DeepSeek.
- `web/` — веб-версия (PWA), размещена на Cloudflare Pages: https://vr1-dictophone.pages.dev. Подробности в `web/README.md`.
- `screenshots/` — снимки экрана.

## Как запустить Android-версию

1. Открыть папку проекта в Android Studio.
2. (Необязательно) добавить ключ DeepSeek в `local.properties`:
   `DEEPSEEK_API_KEY=ваш_ключ`. Ключ можно ввести и в настройках приложения.
3. Запустить на телефоне или эмуляторе.

## Веб-версия

Модели Vosk большие и не хранятся в репозитории. Скачать их: `web\tools\get-models.bat`.

Ключи и секреты (`local.properties`, `web/config.local.js`) в репозиторий не попадают.
