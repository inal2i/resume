# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Интерактивный сайт-резюме Inala Tuaeva в стиле RPG «character sheet». AI-ассистент управляет страницей через структурированный JSON: переставляет модули, меняет темы, создаёт UML-диаграммы и открывает бронирование встречи.

## Commands

### Local development (both services)
```bash
./run_local.sh        # backend :8080 + frontend :5173
```

### Backend only
```bash
cd backend && ./gradlew bootRun
```

### Frontend only
```bash
cd frontend && npm run dev
```

### Build & deploy
```bash
cd frontend && npm run build   # компилирует в backend/src/main/resources/static/
cd backend && ./gradlew bootJar
./deploy.sh                    # SSH-деплой на historeel@historeel.ru:8081
```

## Production

- Хост: **inal.tuaev.ru**
- Проверить логи: `ssh historeel@historeel.ru "tail -n 100 ~/resume/app.log"`
- Задеплоить: `./deploy.sh`
- Коммиты и деплои делать только по явной просьбе пользователя.
- Приложение и watchdog запускаются через `deploy/start.sh` (идемпотентный, копируется на сервер); `deploy.sh` регистрирует в user-crontab строку `@reboot` для автоподъёма после перезагрузки сервера и ежедневный `logrotate` (конфиг `deploy/logrotate.conf`, ротация `app.log`/`watchdog.log` при 50 МБ, copytruncate).

### Watchdog

Независимый health-check процесс на проде, следит за доступностью сайта и не зависит от жизни `resume.jar`.

- Скрипт: `backend/watchdog/watchdog.py` (без внешних зависимостей, только stdlib)
- Раз в 5 минут (`WATCHDOG_CHECK_INTERVAL`) проверяет `GET https://inal.tuaev.ru/`; после 5-минутной стартовой задержки (`WATCHDOG_STARTUP_DELAY`), чтобы не поймать 502 сразу после деплоя, пока JVM поднимается
- После 2 подряд неудачных проверок шлёт письмо на `inal4353@mail.ru` (Gmail SMTP, те же `MAIL_USERNAME`/`MAIL_PASSWORD`, что и `CalendarService`), повторно — не чаще раза в 30 минут; при восстановлении сайта присылает отдельное письмо
- Запускается тем же `./deploy.sh` (шаг 5), поднимается через `nohup` с собственными `watchdog.pid` / `watchdog.log`, независимо от `resume.jar`
- Проверить логи: `ssh historeel@historeel.ru "tail -n 100 ~/resume/watchdog.log"`
- Проверить, что процесс жив: `ssh historeel@historeel.ru "ps aux | grep watchdog.py"`

## Architecture

### Request flow
```
Browser → Vite proxy (/api → :8080) → Spring Boot
```
В production фронтенд собирается в `backend/src/main/resources/static/` и раздаётся вместе с JAR.

### Backend (`backend/src/main/java/dev/inal/resume/`)
- **`agents/ResumeAgent`** — оркестратор мультиагентной системы: `RouterAgent` (GigaChat Lite) классифицирует запрос в категорию (`QuestionCategory`), затем специализированный `AgentNode` из `agents/nodes/` (Resume / Page / Contact / WebSearch / Smalltalk / Owner) обрабатывает его своим узким промптом и своим набором инструментов. Ожидает JSON `{"reply":"…","actions":[…]}`, парсит вручную (ищет первые `{` / `}`). Общие фрагменты промптов — в `agents/Prompts`.
- **`service/ThemeService`** — генерирует AI-палитру цветов через GigaChat.
- **`service/CalendarService`** — Google Calendar FreeBusy API (сервисный аккаунт из `resources/google-calendar-sa.json`), бронирование слотов, отправка email-подтверждения через Gmail SMTP.
- **`api/ChatController`** — `POST /api/chat`, `POST /api/theme`, `POST /api/voice` (голосовой ввод для ESP32S3: сырой PCM → `YandexSttService` → `ResumeAgent`, ответ текстовый).
- **`api/CalendarController`** — `GET /api/calendar/slots?date=`, `POST /api/calendar/book`. Отмена встречи: `GET /api/calendar/cancel/{id}` показывает страницу подтверждения (без побочных эффектов — почтовые сканеры ходят по GET-ссылкам), само удаление — `POST` с кнопки этой страницы; owner-ссылки подписаны HMAC (`CANCEL_SECRET`). `bookSlot` повторяет все ограничения выдачи слотов (рабочие дни/часы, не в прошлом) и `synchronized` против двойного бронирования.
- **`config/RateLimitFilter`** — пер-IP лимит запросов в минуту на платные эндпоинты (`/api/chat`, `/api/voice`, `/api/theme`, `/api/calendar/book`), при превышении — 429 с JSON `{"reply":…}`.
- **`config/SecurityConfig`** — HTTP Basic Auth владельца. Если `CHAT_AUTH_PASSWORD` пуст, owner-режим отключается (генерируется случайный пароль) — сайт работает, залогиниться нельзя.
- **`service/YandexSttService`** — потоковое распознавание речи через Yandex SpeechKit Recognizer v3 (gRPC, `stt.api.cloud.yandex.net:443`). Аудио — сырой PCM 16-bit little-endian mono, 16 кГц (см. `app.yandex.stt-sample-rate`). EOU внешний: конец фразы форсируется сразу после последнего чанка, без ожидания паузы.
- **`config/WebConfig`** — CORS для dev-прокси.

### Frontend (`frontend/src/`)
- **`composables/useStore.js`** — единственный реактивный стор (Vue `reactive`). Содержит весь стейт страницы: список модулей, тему, историю чата. Экспортирует `useStore()` и `startTimers()`.
- **`App.vue`** — корневой компонент, монтирует `ResumeHeader` + `ModulesGrid` + `AiChatPanel`.
- **`components/ModulesGrid.vue`** — рендерит список модулей по `kind`.
- **`components/modules/`** — компоненты модулей: `StackModule`, `ExperienceModule`, `PowersModule`, `AboutModule`, `StatsModule`, `UmlModule` (Mermaid), `CalendarModule`, `SpawnModule` (динамически создаваемые AI).

### Module action system
AI отвечает массивом `actions`, которые `useStore.applyActionsAndCapture()` применяет:
- `highlight` / `promote` — переместить модуль наверх + подсветка
- `theme` — сменить тему (`forge` / `dossier` / `neon`)
- `spawn` — создать новый модуль с произвольным контентом
- `uml` — показать Mermaid-диаграмму в `UmlModule`
- `resize` — изменить ширину модуля (`normal` / `wide`)
- `calendar` — показать модуль бронирования

На странице максимум 5 видимых модулей (`trimToMax`). При отказе `/api/chat` срабатывает локальный `fallback()` на регулярках.

## Environment variables

| Переменная | По умолчанию | Обязательна в prod |
|---|---|---|
| `GIGACHAT_CLIENT_ID` / `GIGACHAT_CLIENT_SECRET` | — | **да** (без них приложение не стартует) |
| `MAIL_USERNAME` / `MAIL_PASSWORD` | — | **да** (SMTP Gmail: письма календаря, контакт-форма, watchdog) |
| `CHAT_AUTH_USER` / `CHAT_AUTH_PASSWORD` | `chat` / — | без пароля owner-режим отключён |
| `CANCEL_SECRET` | — | без него owner-ссылки отмены не работают |
| `GOOGLE_SA_JSON` | файл в resources | сервисный аккаунт Google (base64 JSON) |
| `APP_BASE_URL` | `https://inal.tuaev.ru` | нет |
| `YANDEX_STT_API_KEY` / `YANDEX_TTS_API_KEY` | — | нужны для `/api/voice` |
| `MAILRU_IMAP_PASSWORD` / `GMAIL_IMAP_PASSWORD` / `ZPSHKA_IMAP_PASSWORD` | — | почтовые инструменты OwnerNode |
| `TELEGRAM_API_ID_*` / `TELEGRAM_API_HASH_*` | — | Telegram-инструменты OwnerNode |
| `MAX_TOKEN_PERSONAL` | — | MAX-инструменты OwnerNode |

Сервисный аккаунт Google: файл `backend/src/main/resources/google-calendar-sa.json` **не в репозитории** (`.gitignore`) — локально кладётся в resources, либо задаётся через `GOOGLE_SA_JSON` (base64). Клиент календаря инициализируется лениво: без него сайт стартует, недоступен только календарь.
