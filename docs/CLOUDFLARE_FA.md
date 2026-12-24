# ☁️ راهنمای دیپلوی Cloudflare Worker (تونل Gemini + رله لپ‌تاپ)

Worker جعفر دو کار انجام می‌دهد:

| مسیر | کاربرد |
|---|---|
| `/gemini/*` | پروکسی امن به Google Gemini برای دور زدن تحریم/فیلترینگ و مخفی کردن کلید |
| `/relay` و `/` | رله WebSocket بین گوشی و `pc/agent.py` (دستور ترمینال، اسکرین‌شات، ایجنت‌ها) |
| `/health` | تست سلامت سرویس |

---

## روش ۱: اسکریپت خودکار (پیشنهادی) ⚡

### لینوکس / مک
```bash
cd pc/worker
./setup.sh
```
اسکریپت این کارها را انجام می‌دهد:
1. بررسی Node.js
2. لاگین به Cloudflare (یا استفاده از `CLOUDFLARE_API_TOKEN`)
3. پیشنهاد تولید خودکار `TOKEN` رله (۶۴ کاراکتر امن)
4. دیپلوی Worker
5. ذخیره secretهای `TOKEN`، `PROXY_TOKEN` (اختیاری) و `GEMINI_API_KEY` (اختیاری)
6. نمایش آدرس Worker و مقادیری که باید در اپ وارد کنید

### ویندوز
```bat
cd pc\worker
setup.bat
```
همان مراحل را به‌صورت تعاملی انجام می‌دهد.

> اگر سرور/ترمینال بدون مرورگر دارید، یک API Token از داشبورد Cloudflare بسازید (My Profile ← API Tokens ← Edit Cloudflare Workers) و قبل از اجرا ست کنید:
> ```bash
> export CLOUDFLARE_API_TOKEN=...
> ./setup.sh
> ```

---

## روش ۲: دیپلوی دستی با Wrangler

```bash
cd pc/worker
npm install                 # نصب wrangler (اختیاری؛ npx هم کافی است)
npx wrangler login          # یا export CLOUDFLARE_API_TOKEN=...
npx wrangler deploy

npx wrangler secret put TOKEN             # حداقل ۳۲ کاراکتر (اجباری)
npx wrangler secret put PROXY_TOKEN       # اختیاری؛ اگر ندهی از TOKEN استفاده می‌شود
npx wrangler secret put GEMINI_API_KEY    # اختیاری؛ کلید Gemini در سرور می‌ماند
```

بعد از `deploy` آدرسی مثل `https://jafar-relay.your-name.workers.dev` می‌گیرید.

### تست سریع
```bash
curl https://jafar-relay.your-name.workers.dev/health
# {"ok":true,"service":"jafar-relay"}
```

---

## روش ۳: از داشبورد Cloudflare (بدون ترمینال)

1. در داشبورد Cloudflare به **Workers & Pages** بروید و **Create Worker** بزنید (نام مثلاً `jafar-relay`).
2. کد فایل `pc/worker/worker.js` را کامل کپی و در ادیتور Worker جای‌گذاری کنید و Deploy کنید.
3. به **Settings ← Bindings** بروید:
   - **Durable Object binding:** نام `RELAY`، کلاس `Relay`
   - در **Migrations** یک migration با tag `v1` و کلاس `Relay` (نوع SQLite) اضافه کنید. (Wrangler این کار را خودکار با `wrangler.toml` انجام می‌دهد.)
4. در **Settings ← Variables and Secrets** این‌ها را به‌صورت **Secret** اضافه کنید:
   - `TOKEN` (اجباری، ۳۲+ کاراکتر)
   - `PROXY_TOKEN` (اختیاری)
   - `GEMINI_API_KEY` (اختیاری)
5. Deploy کنید. آدرس `https://jafar-relay.<subdomain>.workers.dev` را بردارید.

> اگر با کد مستقیم در داشبورد کار می‌کنید، `wrangler.toml` استفاده نمی‌شود؛ بنابراین binding و migration را حتماً دستی تنظیم کنید وگرنه `/relay` خطای ۵۰۰ می‌دهد.

---

## تنظیمات اپ بعد از دیپلوی

در اپ: `⚙ تنظیمات ← هوش مصنوعی`:

| فیلد | مقدار |
|---|---|
| آدرس پایه Gemini یا تونل Worker | `https://<worker-url>/gemini` |
| توکن تونل Worker | `PROXY_TOKEN` (یا همان `TOKEN` اگر PROXY_TOKEN نگذاشتی) |
| کلید Gemini | اگر `GEMINI_API_KEY` را در Worker گذاشتی **خالی** بگذار؛ وگرنه کلید Gemini خودت را وارد کن |

در اپ: `⚙ تنظیمات ← اتصال لپ‌تاپ`:

| فیلد | مقدار |
|---|---|
| آدرس رله Worker | `https://<worker-url>` |
| توکن رله | همان `TOKEN` (۳۲+ کاراکتری) |

دکمه‌های **«تست اتصال مدل»** و **«تست اتصال لپ‌تاپ»** در تنظیمات برای بررسی سریع هستند.

---

## متغیرها و امنیت

| Secret | اجباری؟ | توضیح |
|---|---|---|
| `TOKEN` | ✅ | توکن رله و همچنین پیش‌فرض توکن تونل؛ حداقل ۳۲ کاراکتر. طول کمتر باعث خطای ۵۰۰ در ورکر می‌شود. |
| `PROXY_TOKEN` | ❌ | توکن جدا برای `/gemini`؛ اگر نباشد از `TOKEN` استفاده می‌شود. |
| `GEMINI_API_KEY` | ❌ | کلید Gemini در خود Worker می‌ماند و در گوشی ذخیره نمی‌شود. |

نکات امنیتی:
- `TOKEN` و `PROXY_TOKEN` را هیچ‌وقت در گیت‌هاب/اسکرین‌شات منتشر نکنید.
- Worker فقط مسیرهای `/v1beta/...` و `/v1/...` را به Google فوروارد می‌کند و بدون توکن درست، ۴۰۱ برمی‌گرداند.
- اگر توکن لو رفت، با `npx wrangler secret put TOKEN` مقدار جدید بگذارید و در اپ و `pc/.env` به‌روزرسانی کنید.
- می‌توانید در داشبورد Cloudflare مسیر Worker را با Custom Domain یا Access محدودتر کنید.

---

## به‌روزرسانی Worker

بعد از `git pull`:
```bash
cd pc/worker
npx wrangler deploy
```
Secretها حفظ می‌شوند. برای تغییر secret کافی است دوباره `npx wrangler secret put NAME` بزنید.

برای دیدن لاگ زنده:
```bash
npx wrangler tail
```

---

## عیب‌یابی سریع

| علامت | علت رایج | راه‌حل |
|---|---|---|
| `unauthorized` یا ۴۰۱ در تست مدل | توکن تونل اشتباه است | مقدار `X-Jafar-Token` اپ را با `PROXY_TOKEN`/`TOKEN` یکی کن |
| `unauthorized` در تست لپ‌تاپ | `JAFAR_TOKEN` با `TOKEN` ورکر یکی نیست | `pc/.env` را اصلاح کن |
| خطای ۵۰۰ «TOKEN secret must be at least 32 characters» | TOKEN کوتاه است | با `setup.sh` یا دستی یک توکن ۳۲+ کاراکتری بگذار |
| `لپ‌تاپ وصل نیست` | agent اجرا نشده یا وصل نشده | `pc/agent.py` را با `JAFAR_URL=wss://...` اجرا کن |
| ۴۰۴/۴۰۰ روی `/gemini` | آدرس پایه در اپ بدون `/gemini` یا مسیر اشتباه | باید به شکل `https://worker.workers.dev/gemini` باشد |
| Worker خطای Durable Object می‌دهد | binding/migration در داشبورد تنظیم نشده | از `wrangler.toml` و `wrangler deploy` استفاده کن یا دستی تنظیم کن |
