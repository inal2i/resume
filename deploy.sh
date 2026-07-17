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

# ── 3. Копируем JAR, .env и watchdog на сервер ───────────────────────────────
echo "▶ Копирование на сервер..."
ssh "$SERVER" "mkdir -p $DEPLOY_DIR"
scp "$JAR_PATH" "$SERVER:$DEPLOY_DIR/$JAR_NAME"
scp "$SCRIPT_DIR/.env" "$SERVER:$DEPLOY_DIR/.env"
scp "$SCRIPT_DIR/backend/watchdog/watchdog.py" "$SERVER:$DEPLOY_DIR/watchdog.py"

# ── 4. Перезапуск приложения ─────────────────────────────────────────────────
echo "▶ Запуск приложения..."
ssh "$SERVER" bash -s -- "$DEPLOY_DIR" "$JAR_NAME" "$APP_PORT" << 'ENDSSH'
set -e
DEPLOY_DIR="$1"
JAR_NAME="$2"
APP_PORT="$3"

if [ -f "$DEPLOY_DIR/.env" ]; then
  set -a; source "$DEPLOY_DIR/.env"; set +a
fi

if pgrep -f "java.*$JAR_NAME" > /dev/null 2>&1; then
    echo "  Останавливаю старый процесс..."
    pkill -f "java.*$JAR_NAME" || true
    for i in $(seq 1 15); do
        pgrep -f "java.*$JAR_NAME" > /dev/null 2>&1 || break
        sleep 1
    done
    if pgrep -f "java.*$JAR_NAME" > /dev/null 2>&1; then
        echo "  Процесс не завершился за 15 с, kill -9..."
        pkill -9 -f "java.*$JAR_NAME" || true
        sleep 1
    fi
fi

# Ротация: не затираем историю логов при деплое, при превышении 100 МБ
# сдвигаем текущий лог в app.log.1 (хранится одна предыдущая копия)
if [ -f "$DEPLOY_DIR/app.log" ] && [ "$(stat -c%s "$DEPLOY_DIR/app.log")" -gt 104857600 ]; then
    mv "$DEPLOY_DIR/app.log" "$DEPLOY_DIR/app.log.1"
fi

nohup java -jar "$DEPLOY_DIR/$JAR_NAME" \
    --server.port="$APP_PORT" \
    >> "$DEPLOY_DIR/app.log" 2>&1 < /dev/null &
echo "$!" > "$DEPLOY_DIR/app.pid"
echo "✓ Готово. PID: $(cat $DEPLOY_DIR/app.pid)"

# ── 5. Перезапуск watchdog-агента (независимо от приложения) ────────────────
echo "▶ Запуск watchdog..."
if pgrep -f "python3.*watchdog.py" > /dev/null 2>&1; then
    echo "  Останавливаю старый watchdog..."
    pkill -f "python3.*watchdog.py" || true
    for i in $(seq 1 15); do
        pgrep -f "python3.*watchdog.py" > /dev/null 2>&1 || break
        sleep 1
    done
    if pgrep -f "python3.*watchdog.py" > /dev/null 2>&1; then
        pkill -9 -f "python3.*watchdog.py" || true
        sleep 1
    fi
fi

nohup python3 "$DEPLOY_DIR/watchdog.py" \
    >> "$DEPLOY_DIR/watchdog.log" 2>&1 < /dev/null &
echo "$!" > "$DEPLOY_DIR/watchdog.pid"
echo "✓ Watchdog готов. PID: $(cat $DEPLOY_DIR/watchdog.pid)"
ENDSSH
