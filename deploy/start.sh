#!/usr/bin/env bash
# Поднимает resume.jar и watchdog.py, если они ещё не запущены.
# Идемпотентен: безопасно вызывать повторно. Используется deploy.sh после
# остановки старых процессов и cron-строкой @reboot для автоподъёма после
# перезагрузки сервера (без него nohup-процессы после ребута не вернутся,
# а watchdog даже не пришлёт письмо — он тоже мёртв).

DEPLOY_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_PORT="${APP_PORT:-8081}"
cd "$DEPLOY_DIR"

if [ -f "$DEPLOY_DIR/.env" ]; then
  set -a; . "$DEPLOY_DIR/.env"; set +a
fi

if ! pgrep -f "java.*resume.jar" > /dev/null 2>&1; then
    nohup java -jar "$DEPLOY_DIR/resume.jar" \
        --server.port="$APP_PORT" \
        >> "$DEPLOY_DIR/app.log" 2>&1 < /dev/null &
    echo "$!" > "$DEPLOY_DIR/app.pid"
    echo "✓ resume.jar запущен. PID: $(cat "$DEPLOY_DIR/app.pid")"
else
    echo "  resume.jar уже работает"
fi

if ! pgrep -f "python3.*watchdog.py" > /dev/null 2>&1; then
    nohup python3 "$DEPLOY_DIR/watchdog.py" \
        >> "$DEPLOY_DIR/watchdog.log" 2>&1 < /dev/null &
    echo "$!" > "$DEPLOY_DIR/watchdog.pid"
    echo "✓ watchdog запущен. PID: $(cat "$DEPLOY_DIR/watchdog.pid")"
else
    echo "  watchdog уже работает"
fi
