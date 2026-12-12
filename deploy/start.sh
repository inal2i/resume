#!/bin/bash
# Запуск приложения inal.tuaev.ru (resume.jar) на порту 8081
cd /home/oklad/resume
set -a; source .env; set +a
nohup java -jar resume.jar \
  --server.port=8081 \
  --app.media-path=/home/oklad/resume/media/ \
  --app.watchdog.log-path=/home/oklad/resume/watchdog.log \
  >> app.log 2>&1 &
echo $! > app.pid
echo "Запущено, pid $(cat app.pid)"
