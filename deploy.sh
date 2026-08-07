#!/usr/bin/env bash
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

if [ -f "$SCRIPT_DIR/.env" ]; then
  set -a; source "$SCRIPT_DIR/.env"; set +a
fi

SERVER="historeel@historeel.ru"
DEPLOY_DIR="/home/historeel/resume"
JAR_NAME="resume.jar"
APP_PORT=8081

# ── 1. Сборка фронтенда ──────────────────────────────────────────────────────
echo "▶ Сборка фронтенда..."
cd "$SCRIPT_DIR/frontend"
npm run build

# ── 2. Сборка backend JAR ────────────────────────────────────────────────────
echo "▶ Сборка backend JAR..."
cd "$SCRIPT_DIR/backend"
./gradlew bootJar -q

JAR_PATH=$(find "$SCRIPT_DIR/backend/build/libs" -name "*.jar" ! -name "*plain*" | head -1)
echo "  JAR: $JAR_PATH"

# ── 3. Копируем JAR, .env, watchdog и служебные файлы на сервер ──────────────
echo "▶ Копирование на сервер..."
ssh "$SERVER" "mkdir -p $DEPLOY_DIR"
scp "$JAR_PATH" "$SERVER:$DEPLOY_DIR/$JAR_NAME"
scp "$SCRIPT_DIR/.env" "$SERVER:$DEPLOY_DIR/.env"
scp "$SCRIPT_DIR/backend/watchdog/watchdog.py" "$SERVER:$DEPLOY_DIR/watchdog.py"
scp "$SCRIPT_DIR/deploy/start.sh" "$SERVER:$DEPLOY_DIR/start.sh"
scp "$SCRIPT_DIR/deploy/logrotate.conf" "$SERVER:$DEPLOY_DIR/logrotate.conf"

# ── 4. Перезапуск приложения и watchdog ──────────────────────────────────────
echo "▶ Перезапуск..."
ssh "$SERVER" bash -s -- "$DEPLOY_DIR" "$JAR_NAME" "$APP_PORT" << 'ENDSSH'
set -e
DEPLOY_DIR="$1"
JAR_NAME="$2"
APP_PORT="$3"
export APP_PORT

chmod +x "$DEPLOY_DIR/start.sh"

stop_process() {
    local pattern="$1"
    if pgrep -f "$pattern" > /dev/null 2>&1; then
        echo "  Останавливаю: $pattern..."
        pkill -f "$pattern" || true
        for i in $(seq 1 15); do
            pgrep -f "$pattern" > /dev/null 2>&1 || break
            sleep 1
        done
        if pgrep -f "$pattern" > /dev/null 2>&1; then
            echo "  Процесс не завершился за 15 с, kill -9..."
            pkill -9 -f "$pattern" || true
            sleep 1
        fi
    fi
}

stop_process "java.*$JAR_NAME"
stop_process "python3.*watchdog.py"

"$DEPLOY_DIR/start.sh"

# ── 5. cron: автоподъём после ребута + ежедневный logrotate ──────────────────
# Идемпотентно: строки с маркером пересоздаются, остальной crontab не трогаем
CRON_MARKER="# resume-managed"
( crontab -l 2>/dev/null | grep -v "$CRON_MARKER" || true
  echo "@reboot sleep 30 && $DEPLOY_DIR/start.sh >> $DEPLOY_DIR/app.log 2>&1 $CRON_MARKER"
  echo "17 3 * * * /usr/sbin/logrotate -s $DEPLOY_DIR/logrotate.state $DEPLOY_DIR/logrotate.conf $CRON_MARKER"
) | crontab -
echo "✓ cron настроен (автоподъём после ребута, ротация логов)"
ENDSSH
