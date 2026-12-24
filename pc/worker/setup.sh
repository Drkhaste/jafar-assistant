#!/usr/bin/env bash
# Interactive one-command deploy helper for the Jafar Cloudflare Worker (Linux/macOS)
set -euo pipefail
cd "$(dirname "$0")"

if ! command -v node >/dev/null 2>&1; then
  echo "❌ Node.js نصب نیست. Node 18+ را از https://nodejs.org نصب کن."
  exit 2
fi

WRANGLER="npx --yes wrangler@latest"

echo "☁️  دیپلوی Jafar Relay Worker روی Cloudflare"
echo "────────────────────────────────────────────"

# Login / token check
if [ -n "${CLOUDFLARE_API_TOKEN:-}" ]; then
  echo "✅ از CLOUDFLARE_API_TOKEN محیط استفاده می‌شود."
else
  if ! $WRANGLER whoami >/dev/null 2>&1; then
    echo "🔐 ورود به Cloudflare (مرورگر باز می‌شود یا لینک لاگین را نشان می‌دهد)…"
    $WRANGLER login || {
      echo "❌ ورود ناموفق بود. اگر سرور بدون مرورگر است، CLOUDFLARE_API_TOKEN را ست کن."
      exit 1
    }
  fi
fi

# Relay token
DEFAULT_TOKEN="$(python3 -c 'import secrets; print(secrets.token_hex(24))' 2>/dev/null || \
  openssl rand -hex 24 2>/dev/null || date +%s%N | sha256sum | cut -c1-48)"
echo
read -r -p "توکن رله TOKEN (Enter = تولید خودکار): " RELAY_TOKEN || true
if [ -z "${RELAY_TOKEN:-}" ]; then
  RELAY_TOKEN="$DEFAULT_TOKEN"
fi
if [ ${#RELAY_TOKEN} -lt 32 ]; then
  echo "❌ توکن باید حداقل ۳۲ کاراکتر باشد."
  exit 2
fi

echo
read -r -p "توکن جداگانه برای تونل Gemini (PROXY_TOKEN) [Enter = استفاده از همان TOKEN]: " PROXY_TOKEN_INPUT || true
echo
read -r -s -p "کلید Gemini API برای نگه‌داری در Worker (اختیاری، Enter = رد شدن): " GEMINI_KEY_INPUT || true
echo
echo

echo "🚀 در حال دیپلوی Worker…"
DEPLOY_OUT="$($WRANGLER deploy 2>&1)" || {
  echo "$DEPLOY_OUT"
  echo "❌ دیپلوی ناموفق بود. خروجی بالا را بررسی کن."
  exit 1
}
echo "$DEPLOY_OUT"

echo "🔑 ذخیره secretها…"
printf '%s' "$RELAY_TOKEN" | $WRANGLER secret put TOKEN >/dev/null
if [ -n "${PROXY_TOKEN_INPUT:-}" ]; then
  if [ ${#PROXY_TOKEN_INPUT} -lt 16 ]; then
    echo "❌ PROXY_TOKEN باید حداقل ۱۶ کاراکتر باشد."
    exit 2
  fi
  printf '%s' "$PROXY_TOKEN_INPUT" | $WRANGLER secret put PROXY_TOKEN >/dev/null
  TUNNEL_TOKEN="$PROXY_TOKEN_INPUT"
else
  TUNNEL_TOKEN="$RELAY_TOKEN"
fi
if [ -n "${GEMINI_KEY_INPUT:-}" ]; then
  printf '%s' "$GEMINI_KEY_INPUT" | $WRANGLER secret put GEMINI_API_KEY >/dev/null
fi

URL="$(echo "$DEPLOY_OUT" | grep -Eo 'https://[a-zA-Z0-9.-]+\.workers\.dev' | tail -1 || true)"
echo
echo "✅ Worker با موفقیت دیپلوی شد!"
echo "────────────────────────────────────────────"
if [ -n "$URL" ]; then
  echo "🌐 آدرس Worker: $URL"
  echo
  echo "در اپ اندروید ← تنظیمات وارد کن:"
  echo "  آدرس پایه Gemini/تونل:  ${URL}/gemini"
  echo "  توکن تونل:               $TUNNEL_TOKEN"
  echo "  آدرس رله لپ‌تاپ:         $URL"
  echo "  توکن رله لپ‌تاپ:         $RELAY_TOKEN"
else
  echo "آدرس Worker در خروجی بالا نمایش داده شده (شبیه https://jafar-relay.xxx.workers.dev)."
  echo "  Gemini base URL = <worker-url>/gemini"
  echo "  Tunnel token    = $TUNNEL_TOKEN"
  echo "  PC relay URL    = <worker-url>"
  echo "  PC relay token  = $RELAY_TOKEN"
fi
echo
echo "🔐 TOKEN رله: $RELAY_TOKEN"
[ -n "${GEMINI_KEY_INPUT:-}" ] && echo "✅ GEMINI_API_KEY در Worker ذخیره شد (در اپ لازم نیست کلید بدهی)." || echo "ℹ️ کلید Gemini در Worker ذخیره نشد؛ در اپ تنظیمات کلید را وارد کن."
echo
echo "فایل pc/.env را بساز و JAFAR_URL و JAFAR_TOKEN را همان‌جا بگذار (راهنما: docs/PC_AGENT_FA.md)."
