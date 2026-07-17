#!/usr/bin/env python3
"""CLI-чат с агентом резюме как авторизованный пользователь (BasicAuth из .env).

Интерактивно:  ./chat_cli.py
Один вопрос:   ./chat_cli.py "какие письма пришли сегодня?"
Другой хост:   CHAT_URL=http://localhost:8080 ./chat_cli.py
"""

import base64
import json
import os
import readline  # noqa: F401 — история и редактирование строки в input()
import sys
import urllib.error
import urllib.request
from pathlib import Path

DEFAULT_URL = "https://inal.tuaev.ru"
ENV_FILE = Path(__file__).resolve().parent / ".env"


def load_env(path):
    env = {}
    if path.exists():
        for line in path.read_text().splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, _, value = line.partition("=")
            env[key.strip()] = value.strip().strip("'\"")
    return env


def build_request(base_url, auth_header, messages):
    body = json.dumps({"messages": messages}).encode()
    req = urllib.request.Request(
        base_url.rstrip("/") + "/api/chat",
        data=body,
        method="POST",
        headers={"Content-Type": "application/json", "Authorization": auth_header},
    )
    return req


def ask(base_url, auth_header, messages):
    req = build_request(base_url, auth_header, messages)
    with urllib.request.urlopen(req, timeout=120) as res:
        return json.loads(res.read().decode())


def print_reply(data):
    print(f"\n\033[36magent>\033[0m {data.get('reply', '…')}")
    actions = data.get("actions") or []
    if actions:
        kinds = ", ".join(a.get("type", "?") for a in actions)
        print(f"\033[90m  [actions: {kinds}]\033[0m")
    sources = data.get("sources") or []
    for s in sources:
        print(f"\033[90m  [source: {s}]\033[0m")
    print()


def main():
    env = load_env(ENV_FILE)
    user = os.environ.get("CHAT_AUTH_USER") or env.get("CHAT_AUTH_USER")
    password = os.environ.get("CHAT_AUTH_PASSWORD") or env.get("CHAT_AUTH_PASSWORD")
    if not user or not password:
        sys.exit(f"CHAT_AUTH_USER / CHAT_AUTH_PASSWORD не найдены (искал в {ENV_FILE})")

    base_url = os.environ.get("CHAT_URL", DEFAULT_URL)
    token = base64.b64encode(f"{user}:{password}".encode()).decode()
    auth_header = f"Basic {token}"

    messages = []

    def send(text):
        messages.append({"role": "user", "text": text})
        try:
            data = ask(base_url, auth_header, messages)
        except urllib.error.HTTPError as e:
            messages.pop()
            print(f"\033[31mHTTP {e.code}: {e.read().decode(errors='replace')[:500]}\033[0m")
            return
        except (urllib.error.URLError, TimeoutError) as e:
            messages.pop()
            print(f"\033[31mОшибка соединения: {e}\033[0m")
            return
        messages.append({"role": "assistant", "text": data.get("reply", "")})
        print_reply(data)

    one_shot = " ".join(sys.argv[1:]).strip()
    if one_shot:
        send(one_shot)
        return

    print(f"Чат с агентом {base_url} (пользователь: {user}). Выход: Ctrl+D или /q")
    while True:
        try:
            text = input("\033[33myou>\033[0m ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            break
        if not text:
            continue
        if text in ("/q", "/quit", "/exit"):
            break
        send(text)


if __name__ == "__main__":
    main()
