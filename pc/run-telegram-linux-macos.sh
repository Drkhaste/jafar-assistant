#!/usr/bin/env bash
# Jafar Telegram bridge launcher for Linux and macOS
set -euo pipefail
cd "$(dirname "$0")"

if [ -f ".env" ]; then
  set -a
  # shellcheck disable=SC1091
  . "./.env"
  set +a
fi

if [ -z "${TELEGRAM_BOT_TOKEN:-}" ] || [ -z "${TELEGRAM_ALLOWED_CHAT_IDS:-}" ]; then
  echo "❌ TELEGRAM_BOT_TOKEN و TELEGRAM_ALLOWED_CHAT_IDS تنظیم نشده‌اند."
  echo "   مقادیر را در فایل pc/.env بگذار (از .env.example کپی کن)."
  exit 2
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "❌ python3 پیدا نشد. اول Python 3.10+ را نصب کن."
  exit 2
fi

if [ ! -x ".venv/bin/python" ]; then
  echo "⏳ ساخت محیط مجازی Python…"
  python3 -m venv .venv || {
    echo "❌ ساخت venv ناموفق بود. در اوبونتو/دبیان python3-venv را نصب کن: sudo apt install python3-venv"
    exit 1
  }
fi

. ".venv/bin/activate"
if ! python -c "import websockets, mss, PIL, psutil" >/dev/null 2>&1; then
  echo "⏳ نصب وابستگی‌ها…"
  python -m pip install --quiet --upgrade pip
  python -m pip install --quiet -r requirements.txt
fi

echo "🤖 اجرای ربات تلگرام جعفر… (برای توقف Ctrl+C)"
exec python telegram_bot.py
