#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Telegram bridge for Jafar PC Agent
==================================
Control the laptop from Telegram without opening the Android app.

Setup:
  1) Create a bot with @BotFather and get its token.
  2) Send a message to your bot, then find your chat id (send /id to the bot after
     temporarily allowing it, or check @userinfobot). Put allowed ids in env.
  3) Run on the laptop:
       TELEGRAM_BOT_TOKEN=123:abc \
       TELEGRAM_ALLOWED_CHAT_IDS=111111111 \
       python pc/telegram_bot.py

Commands:
  /run <shell command>      run a shell command
  /shot                     screenshot of the laptop
  /open <app|path|url>      open an application / file / URL
  /term [command]           open a graphical terminal (optionally running command)
  /agents                   list coding agents (OpenCode, Hermes, ...)
  /startagent <kind> [prompt]  start an agent (opencode, hermes, claude, codex, ...)
  /stopagent <id>           stop a managed agent
  /log <id>                 show agent log
  /sys                      system info
  /id                       show current chat id
  /help                     help

Natural language (Persian or English):
  Set GEMINI_API_KEY (and optionally GEMINI_MODEL, GEMINI_BASE_URL) and simply send
  a message like «از لپ‌تاپ اسکرین‌شات بگیر» or «ایجنت OpenCode رو روی پروژه اجرا کن».
  The bot uses Gemini function-calling to run the right laptop action.
"""

import asyncio
import base64
import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from agent import handle  # noqa: E402

BOT_TOKEN = os.environ.get("TELEGRAM_BOT_TOKEN", "").strip()
ALLOWED_IDS = {
    s.strip() for s in os.environ.get("TELEGRAM_ALLOWED_CHAT_IDS", "").split(",") if s.strip()
}
GEMINI_KEY = os.environ.get("GEMINI_API_KEY", "").strip()
GEMINI_MODEL = os.environ.get("GEMINI_MODEL", "gemini-2.5-flash").strip()
GEMINI_BASE = os.environ.get("GEMINI_BASE_URL", "https://generativelanguage.googleapis.com").strip().rstrip("/")

HELP_TEXT = """🤖 دستیار جعفر روی لپ‌تاپ

دستورات:
/run <دستور> — اجرای دستور شل
/shot — اسکرین‌شات از صفحه
/open <برنامه|مسیر|لینک> — باز کردن برنامه یا فایل
/term [دستور] — باز کردن ترمینال
/agents — لیست ایجنت‌ها و ابزارها
/startagent <نوع> [پرامپت] — اجرای ایجنت (opencode, hermes, claude, codex, ...)
/stopagent <شناسه> — توقف ایجنت
/log <شناسه> — لاگ ایجنت
/sys — اطلاعات سیستم
/id — نمایش شناسه چت
/help — همین راهنما

اگر GEMINI_API_KEY ست شده باشد، می‌توانی طبیعی هم بنویسی؛ مثلاً:
«اسکرین‌شات بگیر» یا «تو پوشه پروژه یه ایجنت باز کن که تست‌ها رو چک کنه»."""


# ---------------------------------------------------------------------------------------------
# Telegram Bot API (stdlib only)
# ---------------------------------------------------------------------------------------------

def tg_request(method: str, params: dict | None = None, timeout: int = 70) -> dict:
    url = f"https://api.telegram.org/bot{BOT_TOKEN}/{method}"
    data = json.dumps(params or {}).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"Telegram HTTP {e.code}: {body[:300]}") from e


def send_message(chat_id: str, text: str) -> None:
    text = (text or "").strip() or "(پاسخی دریافت نشد)"
    # Telegram max message length is 4096 characters
    chunks = [text[i:i + 3900] for i in range(0, len(text), 3900)]
    for chunk in chunks:
        try:
            tg_request("sendMessage", {"chat_id": chat_id, "text": chunk})
        except Exception as exc:
            print(f"[telegram] sendMessage failed: {exc}", flush=True)


def send_photo(chat_id: str, image_b64: str, caption: str = "") -> None:
    try:
        raw = base64.b64decode(image_b64)
    except Exception:
        send_message(chat_id, "❌ تصویر اسکرین‌شات نامعتبر بود.")
        return
    boundary = "----JafarBoundary" + str(int(time.time() * 1000))
    parts = []
    parts.append(f"--{boundary}\r\nContent-Disposition: form-data; name=\"chat_id\"\r\n\r\n{chat_id}\r\n".encode())
    if caption:
        parts.append(
            f"--{boundary}\r\nContent-Disposition: form-data; name=\"caption\"\r\n\r\n{caption[:1000]}\r\n".encode("utf-8")
        )
    parts.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"screen.jpg\"\r\n"
        f"Content-Type: image/jpeg\r\n\r\n".encode()
    )
    parts.append(raw)
    parts.append(f"\r\n--{boundary}--\r\n".encode())
    body = b"".join(parts)
    url = f"https://api.telegram.org/bot{BOT_TOKEN}/sendPhoto"
    req = urllib.request.Request(
        url, data=body,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
    )
    try:
        with urllib.request.urlopen(req, timeout=70) as resp:
            resp.read()
    except Exception as exc:
        print(f"[telegram] sendPhoto failed: {exc}", flush=True)
        send_message(chat_id, "اسکرین‌شات گرفته شد ولی ارسال عکس ناموفق بود.")


def format_result(res: dict) -> str:
    if not res.get("ok", True):
        return "❌ " + (res.get("error") or res.get("out") or "انجام نشد.")
    out = res.get("out") or res.get("message") or "✅ انجام شد."
    return out


# ---------------------------------------------------------------------------------------------
# Telegram command handlers
# ---------------------------------------------------------------------------------------------

async def answer_command(chat_id: str, text: str) -> None:
    parts = text.strip().split(None, 1)
    cmd = parts[0].lower().split("@")[0]
    rest = parts[1].strip() if len(parts) > 1 else ""

    if cmd in ("/start", "/help"):
        send_message(chat_id, HELP_TEXT)
        return
    if cmd == "/id":
        send_message(chat_id, f"chat_id = {chat_id}")
        return
    if cmd == "/run":
        if not rest:
            send_message(chat_id, "مثال: /run uname -a")
            return
        res = await handle({"type": "run", "command": rest})
    elif cmd == "/shot":
        res = await handle({"type": "shot"})
    elif cmd == "/open":
        if not rest:
            send_message(chat_id, "مثال: /open firefox یا /open https://example.com")
            return
        res = await handle({"type": "open_app", "app": rest})
    elif cmd == "/term":
        res = await handle({"type": "open_terminal", "command": rest})
    elif cmd == "/agents":
        res = await handle({"type": "list_agents"})
    elif cmd == "/startagent":
        if not rest:
            send_message(chat_id, "مثال: /startagent opencode تست‌ها را بررسی کن")
            return
        sp = rest.split(None, 1)
        kind = sp[0]
        prompt = sp[1] if len(sp) > 1 else ""
        res = await handle({"type": "start_agent", "kind": kind, "prompt": prompt})
    elif cmd == "/stopagent":
        if not rest:
            send_message(chat_id, "مثال: /stopagent a1b2c3d4")
            return
        res = await handle({"type": "stop_agent", "id": rest})
    elif cmd == "/log":
        if not rest:
            send_message(chat_id, "مثال: /log a1b2c3d4")
            return
        res = await handle({"type": "agent_log", "id": rest})
    elif cmd == "/sys":
        res = await handle({"type": "sysinfo"})
    else:
        send_message(chat_id, "دستور ناشناخته. /help را بزن.")
        return

    if res.get("image"):
        send_photo(chat_id, res["image"], "📸 اسکرین‌شات لپ‌تاپ")
    else:
        send_message(chat_id, format_result(res))


# ---------------------------------------------------------------------------------------------
# Natural language via Gemini function calling
# ---------------------------------------------------------------------------------------------

PC_TOOL_MAP = {
    "run_shell": "run",
    "take_screenshot": "shot",
    "open_app": "open_app",
    "open_terminal": "open_terminal",
    "list_agents": "list_agents",
    "start_agent": "start_agent",
    "stop_agent": "stop_agent",
    "agent_log": "agent_log",
    "sysinfo": "sysinfo",
}


def _schema(props: dict, required: list[str] | None = None) -> dict:
    d = {"type": "OBJECT", "properties": props}
    if required:
        d["required"] = required
    return d


PC_TOOLS = [{
    "functionDeclarations": [
        {
            "name": "run_shell",
            "description": "Run a shell command on the user's Linux laptop.",
            "parameters": _schema({"command": {"type": "STRING", "description": "Shell command"}}, ["command"]),
        },
        {
            "name": "take_screenshot",
            "description": "Take a screenshot of the laptop screen and send it in Telegram.",
            "parameters": _schema({}),
        },
        {
            "name": "open_app",
            "description": "Open an application, file path or URL on the laptop.",
            "parameters": _schema({"app": {"type": "STRING", "description": "App name, path or URL"}}, ["app"]),
        },
        {
            "name": "open_terminal",
            "description": "Open a graphical terminal window on the laptop, optionally running a command.",
            "parameters": _schema({"command": {"type": "STRING", "description": "Optional command"}}),
        },
        {
            "name": "list_agents",
            "description": "List installed and running coding agents (OpenCode, Hermes, Claude, Codex...).",
            "parameters": _schema({}),
        },
        {
            "name": "start_agent",
            "description": "Start a coding agent on the laptop in the background.",
            "parameters": _schema({
                "kind": {"type": "STRING", "description": "opencode, hermes, claude, codex, aider, gemini, shell"},
                "prompt": {"type": "STRING", "description": "Task or prompt for the agent"},
                "cwd": {"type": "STRING", "description": "Working directory"},
            }, ["kind"]),
        },
        {
            "name": "stop_agent",
            "description": "Stop a managed agent by id.",
            "parameters": _schema({"id": {"type": "STRING", "description": "Agent id"}}, ["id"]),
        },
        {
            "name": "agent_log",
            "description": "Read the recent log of a managed agent.",
            "parameters": _schema({"id": {"type": "STRING", "description": "Agent id"}}, ["id"]),
        },
        {
            "name": "sysinfo",
            "description": "Get laptop hostname, OS, uptime, memory, load and disk info.",
            "parameters": _schema({}),
        },
    ]
}]


def gemini_call(contents: list) -> dict:
    url = f"{GEMINI_BASE}/v1beta/models/{GEMINI_MODEL}:generateContent"
    body = {
        "systemInstruction": {
            "parts": [{
                "text": (
                    "تو دستیار کنترل لپ‌تاپ کاربر هستی که از طریق تلگرام دستور می‌گیرد. "
                    "پاسخ‌ها را کوتاه، دقیق و فارسی بده. برای هر کار واقعی روی سیستم حتماً از ابزارها استفاده کن. "
                    "دستورهای خطرناک را بدون درخواست صریح کاربر اجرا نکن و خروجی ابزار را خلاصه بگو."
                )
            }]
        },
        "contents": contents,
        "tools": PC_TOOLS,
        "generationConfig": {"temperature": 0.4, "maxOutputTokens": 1024},
    }
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url, data=data,
        headers={"Content-Type": "application/json", "x-goog-api-key": GEMINI_KEY},
    )
    with urllib.request.urlopen(req, timeout=90) as resp:
        return json.loads(resp.read().decode("utf-8"))


async def answer_natural(chat_id: str, text: str) -> None:
    if not GEMINI_KEY:
        send_message(
            chat_id,
            "برای دستور طبیعی باید GEMINI_API_KEY را در محیط ربات ست کنی. "
            "فعلاً از دستورات /run و /shot و /agents استفاده کن.\n/help"
        )
        return
    contents = [{"role": "user", "parts": [{"text": text}]}]
    try:
        for _ in range(6):
            resp = await asyncio.to_thread(gemini_call, contents)
            cands = resp.get("candidates") or []
            if not cands:
                send_message(chat_id, "پاسخی از مدل دریافت نشد.")
                return
            content = (cands[0].get("content") or {})
            parts = content.get("parts") or []
            contents.append(content)
            calls = [p.get("functionCall") for p in parts if p.get("functionCall")]
            texts = [p.get("text", "") for p in parts if p.get("text") and not p.get("thought")]
            if not calls:
                answer = "".join(texts).strip() or "جوابی از مدل نرسید."
                send_message(chat_id, answer)
                return
            fn_parts = []
            for fc in calls:
                name = fc.get("name", "")
                args = fc.get("args") or {}
                msg_type = PC_TOOL_MAP.get(name)
                if not msg_type:
                    result = {"ok": False, "error": f"ابزار ناشناخته: {name}"}
                else:
                    payload = dict(args)
                    payload["type"] = msg_type
                    if msg_type == "run" and "command" not in payload:
                        payload["command"] = args.get("cmd", "")
                    try:
                        result = await handle(payload)
                    except Exception as exc:
                        result = {"ok": False, "error": str(exc)}
                image = result.get("image")
                if image:
                    await asyncio.to_thread(send_photo, chat_id, image, "📸 اسکرین‌شات لپ‌تاپ")
                tool_out = {k: v for k, v in result.items() if k != "image"}
                tool_out["out"] = str(tool_out.get("out", ""))[:3500]
                fn_parts.append({
                    "functionResponse": {"name": name, "response": tool_out}
                })
            contents.append({"role": "user", "parts": fn_parts})
        send_message(chat_id, "درخواست خیلی طولانی شد؛ ساده‌تر بگو.")
    except Exception as exc:
        send_message(chat_id, f"❌ خطا در پردازش: {exc}")


# ---------------------------------------------------------------------------------------------
# Main polling loop
# ---------------------------------------------------------------------------------------------

async def main() -> None:
    if not BOT_TOKEN:
        print("TELEGRAM_BOT_TOKEN is required.", file=sys.stderr)
        sys.exit(2)
    if not ALLOWED_IDS:
        print("TELEGRAM_ALLOWED_CHAT_IDS is required (comma-separated chat ids).", file=sys.stderr)
        sys.exit(2)
    print(f"[telegram] bot started; allowed chats: {', '.join(sorted(ALLOWED_IDS))}", flush=True)
    offset = 0
    while True:
        try:
            data = await asyncio.to_thread(
                tg_request, "getUpdates",
                {"offset": offset, "timeout": 40, "allowed_updates": ["message"]},
                60,
            )
            for update in data.get("result", []):
                offset = max(offset, int(update.get("update_id", 0)) + 1)
                msg = update.get("message") or {}
                chat = msg.get("chat") or {}
                chat_id = str(chat.get("id", ""))
                text = (msg.get("text") or "").strip()
                if not chat_id or not text:
                    continue
                if chat_id not in ALLOWED_IDS:
                    print(f"[telegram] ignored message from unauthorized chat {chat_id}", flush=True)
                    continue
                if text.startswith("/"):
                    await answer_command(chat_id, text)
                else:
                    await answer_natural(chat_id, text)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            print(f"[telegram] polling error: {exc}", flush=True)
            await asyncio.sleep(4)


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
