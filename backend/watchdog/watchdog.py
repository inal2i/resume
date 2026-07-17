#!/usr/bin/env python3
"""Независимый health-check агент для inal.tuaev.ru.

Работает как отдельный долгоживущий процесс (запускается через deploy.sh
отдельно от resume.jar). Раз в CHECK_INTERVAL_SECONDS дёргает сайт и шлёт
письмо на ALERT_TO при сбое и при восстановлении.
"""

import os
import smtplib
import sys
import time
import urllib.request
import urllib.error
from datetime import datetime
from email.mime.text import MIMEText

URL = os.environ.get("WATCHDOG_URL", "https://inal.tuaev.ru/")
CHECK_INTERVAL_SECONDS = int(os.environ.get("WATCHDOG_CHECK_INTERVAL", "300"))
STARTUP_DELAY_SECONDS = int(os.environ.get("WATCHDOG_STARTUP_DELAY", "300"))
REQUEST_TIMEOUT_SECONDS = 10
FAILURES_BEFORE_ALERT = 2
ALERT_COOLDOWN_SECONDS = 30 * 60

ALERT_TO = os.environ.get("WATCHDOG_ALERT_TO", "inal4353@mail.ru")
ALERT_FROM = "inaltuaev@gmail.com"
SMTP_HOST = "smtp.gmail.com"
SMTP_PORT = 587
SMTP_USERNAME = os.environ.get("MAIL_USERNAME")
SMTP_PASSWORD = os.environ.get("MAIL_PASSWORD")


def log(message):
    timestamp = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    print(f"[{timestamp}] {message}", flush=True)


def check_site():
    try:
        req = urllib.request.Request(URL, headers={"User-Agent": "resume-watchdog"})
        with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT_SECONDS) as resp:
            if resp.status == 200:
                return True, None
            return False, f"HTTP {resp.status}"
    except urllib.error.HTTPError as e:
        return False, f"HTTP {e.code}"
    except Exception as e:
        return False, str(e)


def send_email(subject, body):
    if not SMTP_USERNAME or not SMTP_PASSWORD:
        log("MAIL_USERNAME/MAIL_PASSWORD не заданы, письмо не отправлено")
        return
    msg = MIMEText(body, "plain", "utf-8")
    msg["Subject"] = subject
    msg["From"] = ALERT_FROM
    msg["To"] = ALERT_TO
    try:
        with smtplib.SMTP(SMTP_HOST, SMTP_PORT, timeout=REQUEST_TIMEOUT_SECONDS) as server:
            server.starttls()
            server.login(SMTP_USERNAME, SMTP_PASSWORD)
            server.sendmail(ALERT_FROM, [ALERT_TO], msg.as_string())
        log(f"Письмо отправлено: {subject}")
    except Exception as e:
        log(f"Не удалось отправить письмо: {e}")


def main():
    log(f"Watchdog запущен, проверяю {URL} каждые {CHECK_INTERVAL_SECONDS} с")
    if STARTUP_DELAY_SECONDS > 0:
        log(f"Жду {STARTUP_DELAY_SECONDS} с перед первой проверкой (даю приложению время подняться)")
        time.sleep(STARTUP_DELAY_SECONDS)

    consecutive_failures = 0
    down_alert_sent = False
    last_alert_time = 0.0

    while True:
        ok, error = check_site()
        now = time.time()

        if ok:
            if consecutive_failures >= FAILURES_BEFORE_ALERT and down_alert_sent:
                log("Сайт снова доступен, отправляю письмо о восстановлении")
                send_email(
                    "✅ Сайт inal.tuaev.ru восстановлен",
                    f"Сайт {URL} снова отвечает HTTP 200.\nВремя: {datetime.now()}",
                )
            else:
                log("OK")
            consecutive_failures = 0
            down_alert_sent = False
        else:
            consecutive_failures += 1
            log(f"Сбой проверки ({consecutive_failures}/{FAILURES_BEFORE_ALERT}): {error}")

            if consecutive_failures >= FAILURES_BEFORE_ALERT:
                if not down_alert_sent or (now - last_alert_time) >= ALERT_COOLDOWN_SECONDS:
                    send_email(
                        "⚠ Сайт inal.tuaev.ru недоступен",
                        f"Сайт {URL} не отвечает.\nОшибка: {error}\n"
                        f"Подряд неудачных проверок: {consecutive_failures}\n"
                        f"Время: {datetime.now()}",
                    )
                    down_alert_sent = True
                    last_alert_time = now

        time.sleep(CHECK_INTERVAL_SECONDS)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(0)
