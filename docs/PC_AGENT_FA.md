# 💻 راهنمای اجرای جعفر روی لپ‌تاپ (لینوکس / مک / ویندوز) + تلگرام

ایجنت لپ‌تاپ (`pc/agent.py`) از طریق Cloudflare Worker به گوشی وصل می‌شود و این کارها را انجام می‌دهد:

- اجرای دستور شل (با تأیید در گوشی، خروجی کوتاه‌شده، تایم‌اوت و kill گروه پروسه)
- اسکرین‌شات از صفحه (مولتی‌مانیتور، خروجی JPEG)
- باز کردن برنامه، فایل، پوشه و لینک
- باز کردن ترمینال گرافیکی (با دستور اختیاری)
- لیست ایجنت‌های نصب‌شده/در حال اجرا و مدیریت ایجنت‌ها:
  `opencode`، `hermes`، `claude`، `codex`، `aider`، `gemini`، `shell` و دستور سفارشی
- شروع/توقف/خواندن لاگ ایجنت‌های مدیریت‌شده
- اطلاعات سیستم (hostname، سیستم‌عامل، RAM، load، آپ‌تایم، دیسک)

و ربات تلگرام (`pc/telegram_bot.py`) همان لپ‌تاپ را از تلگرام کنترل می‌کند (با دستور یا زبان طبیعی فارسی/انگلیسی).

---

## ۱) پیش‌نیاز مشترک

- **Python 3.10 یا بالاتر**
- روی لینوکس (اوبونتو/دبیان) اگر خطای venv گرفتی: `sudo apt install python3-venv`
- **Node.js 18+** فقط برای بخش Cloudflare (در [CLOUDFLARE_FA.md](CLOUDFLARE_FA.md))

اسکریپت‌های آماده خودشان `.venv` می‌سازند و `pc/requirements.txt` را نصب می‌کنند.

---

## ۲) تنظیم فایل `.env`

در پوشه `pc/` فایل `.env.example` را کپی کنید و نامش را `.env` بگذارید:

```bash
cp pc/.env.example pc/.env
```

مقادیر لازم:

```env
JAFAR_URL=wss://jafar-relay.xxxxx.workers.dev
JAFAR_TOKEN=<همان TOKEN ورکر، ۳۲+ کاراکتر>
```

مقادیر اختیاری (برای تلگرام):

```env
TELEGRAM_BOT_TOKEN=123456:ABC...
TELEGRAM_ALLOWED_CHAT_IDS=111111111
GEMINI_API_KEY=<کلید Gemini برای زبان طبیعی در تلگرام>
GEMINI_MODEL=gemini-2.5-flash
```

> اسکریپت‌های اجرا این فایل را خودکار می‌خوانند. اگر ترجیح می‌دهید از متغیرهای محیطی سیستم استفاده کنید، آن‌ها را در ترمینال `export` کنید (در ویندوز `set`).

---

## ۳) اجرا روی لینوکس / مک

```bash
# از ریشه پروژه
chmod +x pc/run-agent-linux-macos.sh
./pc/run-agent-linux-macos.sh
```

خروجی موفق: `[jafar] connected to relay`

اگر می‌خواهید ایجنت همیشه در پس‌زمینه روشن بماند (systemd user service):

```bash
# یک‌بار دستی اجرا کنید تا .venv ساخته شود
./pc/run-agent-linux-macos.sh    # سپس Ctrl+C

mkdir -p ~/.config/systemd/user
cp pc/jafar-agent.service ~/.config/systemd/user/
# اگر مسیر پروژه‌ات ~/jafar-assistant نیست، فایل سرویس را ویرایش کن
systemctl --user daemon-reload
systemctl --user enable --now jafar-agent
journalctl --user -u jafar-agent -f
```

> برای اسکرین‌شات و باز کردن ترمینال/برنامه در لینوکس، ایجنت باید در سشن گرافیکی اجرا شود. اگر از SSH اجرا می‌کنید، `DISPLAY` و `XAUTHORITY` کاربر گرافیکی را ست کنید:
> ```bash
> DISPLAY=:0 XAUTHORITY=$HOME/.Xauthority ./pc/run-agent-linux-macos.sh
> ```
> در Wayland، ابزار `mss` معمولاً از طریق XWayland کار می‌کند؛ اگر تصویر سیاه شد، سشن X11 را امتحان کنید یا `pillow`/`mss` را به‌روز کنید.

### تلگرام روی لینوکس/مک
```bash
chmod +x pc/run-telegram-linux-macos.sh
./pc/run-telegram-linux-macos.sh
```

---

## ۴) اجرا روی ویندوز

پیش‌نیاز: Python 3.10+ را از https://python.org نصب کنید و گزینه **Add python.exe to PATH** را هنگام نصب تیک بزنید.

```bat
copy pc\.env.example pc\.env
REM فایل pc\.env را با Notepad باز کن و JAFAR_URL و JAFAR_TOKEN را پر کن
pc\run-agent-windows.bat
```

- اسکریپت با `py -3` یا `python` محیط `.venv` می‌سازد، وابستگی‌ها را نصب و ایجنت را اجرا می‌کند.
- برای تلگرام: `pc\run-telegram-windows.bat`
- اسکرین‌شات با `mss` روی ویندوز کار می‌کند؛ اگر روی سشن Remote Desktop یا قفل‌شده اجرا شود ممکن است تصویر سیاه بدهد.
- برای اجرای خودکار در استارتاپ ویندوز: یک Shortcut از `pc\run-agent-windows.bat` در پوشه Startup بسازید (`Win+R` ← `shell:startup`).

### نکته درباره ایجنت‌ها در ویندوز
- `cmd.exe` و `powershell` همیشه در لیست ابزارها هستند.
- اگر OpenCode/Claude/Codex نصب باشد و در PATH باشد، شناسایی می‌شوند.
- برای دستور سفارشی، در تنظیمات/دستیار از فیلد `command` استفاده کنید (مثلاً `powershell -NoProfile -File ...`).

---

## ۵) تلگرام: ساخت ربات و گرفتن chat id

1. در تلگرام به **@BotFather** پیام بدهید: `/newbot` و نام/یوزرنیم انتخاب کنید. توکن ربات را بردارید.
2. به ربات خودتان پیام بدهید و در `pc/.env` بگذارید:
   ```env
   TELEGRAM_BOT_TOKEN=123456:ABC...
   TELEGRAM_ALLOWED_CHAT_IDS=123456789
   ```
   برای گرفتن chat id می‌توانید از **@userinfobot** استفاده کنید یا موقتاً هر عددی بگذارید و در لاگ ربات `ignored message from unauthorized chat <id>` را ببینید.
3. `GEMINI_API_KEY` را هم بگذارید تا پیام‌های طبیعی فارسی/انگلیسی کار کنند.
4. اسکریپت تلگرام را اجرا کنید و به ربات پیام بدهید:
   - `/start` راهنما
   - `/run uname -a` اجرای دستور
   - `/shot` اسکرین‌شات
   - `/open firefox` یا `/open https://example.com`
   - `/term` باز کردن ترمینال
   - `/agents` لیست ایجنت‌ها و ابزارها
   - `/startagent opencode تست‌ها را بررسی کن`
   - `/stopagent <id>` و `/log <id>`
   - `/sys` اطلاعات سیستم
   - `/id` نمایش chat id
   - پیام طبیعی: «اسکرین‌شات بگیر»، «تو پوشه پروژه یه ایجنت باز کن که باگ‌ها رو چک کنه»

> ⚠️ ربات تلگرام فقط به chat idهای لیست‌شده جواب می‌دهد. توکن ربات را مثل رمز عبور نگه دارید.

---

## ۶) نمونه استفاده از گوشی

در جعفر بگویید یا بنویسید:

- «از لپ‌تاپم اسکرین‌شات بگیر»
- «تو لپ‌تاپ دستور `df -h` رو اجرا کن»
- «ترمینال لپ‌تاپ رو باز کن»
- «برنامه Firefox رو روی لپ‌تاپ باز کن»
- «ایجنت‌های لپ‌تاپ رو لیست کن»
- «یه ایجنت OpenCode روی پوشه پروژه اجرا کن که تست‌ها رو چک کنه»
- «لاگ ایجنت a1b2c3d4 رو ببین»
- «ایجنت a1b2c3d4 رو متوقف کن»
- «اطلاعات سیستم لپ‌تاپ رو بگو»

دستورهای خطرناک یا اجرای ایجنت قبل از اجرا در گوشی پنجره تأیید نشان می‌دهند.

### اولویت ایجنت‌ها در `start_agent`
| kind | دستور پیش‌فرض | نیاز به prompt؟ |
|---|---|---|
| `opencode` | `opencode run "<prompt>"` | بله (حالت headless؛ بدون prompt در ترمینال بازش کن) |
| `hermes` | `hermes "<prompt>"` یا `hermes` | اختیاری |
| `claude` | `claude -p "<prompt>"` یا `claude` | اختیاری |
| `codex` | `codex exec "<prompt>"` یا `codex` | اختیاری |
| `aider` | `aider --message "<prompt>"` یا `aider` | اختیاری |
| `gemini` | `gemini -p "<prompt>"` یا `gemini` | اختیاری |
| `shell` | خود `prompt` به‌عنوان دستور شل | بله |
| `command` سفارشی | با فیلد `command` در ابزار مشخص می‌شود | — |

اگر دستور پیش‌فرض ابزار شما متفاوت است، از فیلد `command` ابزار `pc_start_agent` استفاده کنید یا در `pc/agent.py` تابع `_agent_command` را ویرایش کنید.

---

## ۷) تنظیمات محیطی اضافه

| متغیر | پیش‌فرض | کاربرد |
|---|---|---|
| `JAFAR_STATE_DIR` | `~/.jafar` | محل ذخیره وضعیت و لاگ ایجنت‌ها |
| `JAFAR_CMD_TIMEOUT` | `60` | تایم‌اوت اجرای دستور شل (ثانیه) |
| `GEMINI_MODEL` | `gemini-2.5-flash` | مدل تلگرام |
| `GEMINI_BASE_URL` | `https://generativelanguage.googleapis.com` | در صورت استفاده از تونل برای ربات تلگرام (آدرس `/gemini`) |

---

## ۸) عیب‌یابی

| مشکل | راه‌حل |
|---|---|
| اسکریپت `python3 -m venv` خطا داد | `python3-venv` را نصب کنید (دبیان/اوبونتو) یا از Python رسمی استفاده کنید |
| `connected to relay` نمی‌آید | `JAFAR_URL` باید با `wss://` شروع شود؛ اینترنت/فایروال را چک کنید؛ `wrangler tail` را ببینید |
| «لپ‌تاپ وصل نیست» در اپ | `pc/agent.py` را اجرا کنید؛ `JAFAR_TOKEN` باید با `TOKEN` ورکر یکی باشد |
| اسکرین‌شات خطا/سیاه | در سشن گرافیکی اجرا کنید؛ `pip install mss pillow`؛ در لینوکس `DISPLAY` را ست کنید |
| باز کردن ترمینال/برنامه در لینوکس کار نمی‌کند | یکی از `gnome-terminal`/`konsole`/`xfce4-terminal`/`xterm` نصب باشد و `DISPLAY`/`WAYLAND_DISPLAY` در دسترس باشد |
| ایجنت پیدا نمی‌شود | باید در `PATH` همان محیط اجرای ایجنت باشد (`which opencode`) |
| تلگرام جواب نمی‌دهد | `TELEGRAM_ALLOWED_CHAT_IDS` شامل chat id شما باشد؛ توکن ربات درست باشد؛ لاگ را ببینید |
| در ویندوز `py` نیست | Python را با گزینه Add to PATH نصب کنید یا `python` را در PATH قرار دهید |
