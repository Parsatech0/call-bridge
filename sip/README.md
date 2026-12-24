# اتصال به دنیای واقعی: خط SIM، فورواردینگ اپراتور و SIP

این پوشه دربارهٔ «حالت واقعی» است: وقتی گوشی اندروید یک خط سیم‌کارت واقعی دارد و می‌خواهیم تماس‌های ورودی به آن خط، روی آیفونِ بدون سیم‌کارت زنگ بزنند.

> **صادقانه:** چیزی که این مخزن امروز پیاده کرده، «نیمهٔ زنگ زدن» است: هوک HTTP `/api/v1/hooks/call` با توکن گوشی خط‌دار، آیفون را از راه CallKit زنگ می‌زند. مسیر **صدای دوطرفهٔ تماس‌گیرندهٔ واقعی (PSTN) ↔ آیفون** یک Media Gateway بین SIP و WebRTC لازم دارد که در این مخزن پیاده نشده است (بخش «آنچه برای صدا لازم است» را ببینید). حالت دمو (اندروید → آیفون با WebRTC) کامل است.

## ۱. فورواردینگ تماس سیم‌کارت

اپراتورهای موبایل امکان فوروارد تماس‌های خط به یک شمارهٔ دیگر (مثلاً شمارهٔ SIP شما) را با کدهای MMI می‌دهند:

| هدف | کد MMI |
| --- | --- |
| همهٔ تماس‌ها (همیشه) | `**21*<SIP_NUMBER>#` |
| هنگام مشغولی (Busy) | `**67*<SIP_NUMBER>#` |
| بدون پاسخ (No reply) | `**61*<SIP_NUMBER>#` |
| در دسترس نبودن (Unreachable) | `**62*<SIP_NUMBER>#` |
| لغو همهٔ فورواردها | `##002#` |

کد را در شماره‌گیر گوشیِ خط‌دار بگیرید و دکمهٔ تماس را بزنید (کدها با اپراتور و کشور متفاوت‌اند؛ با اپراتور خودتان تأیید کنید و بدانید ممکن است هزینه داشته باشد).

دکمهٔ «باز کردن کد فورواردینگ» در اپ اندروید، شماره‌گیر را با `*21*<شماره>#` (فوروارد همیشگی) باز می‌کند. اگر می‌خواهید از «رد خودکار» اپ استفاده کنید، کد «هنگام مشغولی» (`**67*…`) را دستی بگیرید:

1. در اپ اندروید کلید «رد خودکار تماس ورودی» را روشن کنید.
2. دکمهٔ «فعال‌سازی دسترسی تشخیص تماس اندروید» را بزنید و نقش Call Screening را به اپ بدهید.
3. حالا تماس ورودی به سیم‌کارت به‌صورت خودکار توسط `LineCallScreeningService` رد می‌شود؛ اپراتور آن را «مشغول» می‌بیند و با قانون `**67*…` به شمارهٔ SIP فوروارد می‌کند.

چرا این کار؟ چون iOS به هیچ اپ ثالثی اجازه نمی‌دهد تماس سیم‌کارتی را مستقیم بگیرد (نه `CallKit` تماس سلولی را به اپ می‌دهد و نه `CallDirectory`/`CallScreening` روی iOS وجود دارد که تماس را به اپ منتقل کند). این معماری، خط واقعی را روی یک شمارهٔ SIP «ترمینیت» می‌کند.

## ۲. زنگ زدن به آیفون از طریق هوک

سرور CallBridge یک هوک HTTP دارد که با توکن گوشی خط‌دار (`ln_…` که اپ اندروید از سرور گرفته) به آیفون زنگ می‌زند:

```bash
curl -sS -X POST "http://SERVER:8787/api/v1/hooks/call" \
  -H "Authorization: Bearer ln_XXXXXXXXXXXX" \
  -H "Content-Type: application/json" \
  -d '{"caller":"+982112345678","callId":"sip-123"}'
```

پاسخ‌ها:

| وضعیت | بدنه | معنی |
| --- | --- | --- |
| `200` | `{"ok":true,"callId":"sip-123"}` | آیفون در حال زنگ زدن است (`call.incoming`) |
| `401` | `{"ok":false,"error":"invalid_token"}` | توکن خط معتبر نیست |
| `404` | `{"ok":false,"error":"room_not_found"}` | اتاقِ این توکن دیگر وجود ندارد |
| `409` | `{"ok":false,"error":"receiver_offline"}` | آیفون به سرور وصل نیست |
| `409` | `{"ok":false,"error":"call_in_progress"}` | تماس دیگری در جریان است |

مسیر رسیدن به توکن: در اپ اندروید بعد از اتصال به سرور، توکن `ln_…` از سرور می‌آید و در `SharedPreferences` ذخیره می‌شود. در نسخهٔ توسعه می‌توانید آن را از لاگ/فایل ترجیحات بردارید یا سرور را در حالت پروکسی با لاگ موقت اجرا کنید؛ در تولید بهتر است توکن توسط پنل مدیریت شما به سرور SIP داده شود. **توکن را در متن باز یا جاوااسکریپت سمت مرورگر قرار ندهید.**

## ۳. وصل کردن پلتفرم SIP به هوک

هر پلتفرمی که بتواند هنگام تماس ورودی به شمارهٔ SIP یک درخواست HTTP بفرستد کار می‌کند: FreeSWITCH (`mod_curl` در دیال‌پلن)، Asterisk (AGI/ARI)، Kamailio (`http_async`)، Twilio (Function)، یا یک گیت‌وی GSM/VoIP که Webhook دارد. ایدهٔ ساده:

```
تماس‌گیرنده ──PSTN──▶ اپراتور ──فوروارد──▶ شمارهٔ SIP (FreeSWITCH/Asterisk/…)
                                                   │
                                                   ├─ 1) POST /api/v1/hooks/call با توکن ln_…
                                                   │      → آیفون زنگ می‌خورد (CallKit)
                                                   └─ 2) (برای صدا) باید Media Gateway دارد
```

نمونهٔ یک آداپتور کوچک Node.js که یک Webhook سادهٔ تلفنی را به هوک CallBridge تبدیل می‌کند:

```js
// sip-adapter.mjs — روی همان ماشین سرور یا کنار PBX اجرا کنید
import http from "node:http";

const BRIDGE_URL = process.env.BRIDGE_URL || "http://127.0.0.1:8787";
const LINE_TOKEN = process.env.LINE_TOKEN; // ln_…
if (!LINE_TOKEN) throw new Error("LINE_TOKEN is required");

http
  .createServer(async (req, res) => {
    if (req.method !== "POST" || req.url !== "/sip/incoming") {
      res.writeHead(404).end();
      return;
    }
    let body = "";
    for await (const chunk of req) {
      body += chunk;
      if (body.length > 4096) return res.writeHead(413).end();
    }
    let data = {};
    try {
      data = JSON.parse(body || "{}");
    } catch {
      return res.writeHead(400).end();
    }
    const upstream = await fetch(`${BRIDGE_URL}/api/v1/hooks/call`, {
      method: "POST",
      headers: { authorization: `Bearer ${LINE_TOKEN}`, "content-type": "application/json" },
      body: JSON.stringify({
        caller: typeof data.caller === "string" ? data.caller.slice(0, 64) : undefined,
        callId: typeof data.callId === "string" ? data.callId.slice(0, 80) : undefined,
      }),
    });
    const result = await upstream.json().catch(() => ({ ok: false, error: "bad_upstream" }));
    res.writeHead(upstream.status, { "content-type": "application/json" }).end(JSON.stringify(result));
  })
  .listen(Number(process.env.PORT || 8790), "0.0.0.0");
```

در FreeSWITCH/Asterisk دیال‌پلن کافی است هنگام تماس ورودی به شمارهٔ SIP، یک درخواست `POST /sip/incoming` با `{"caller":"${caller_id_number}"}` به این آداپتور بفرستید (مثلاً با `mod_curl` یا `curl` از یک AGI). آداپتور را پشت احراز هویت PBX قرار دهید و پورتش را عمومی نکنید.

## ۴. آنچه برای صدا لازم است (Media Gateway)

این نکته را جدی بگیرید: زنگ زدن کافی نیست. وقتی کاربر روی آیفون پاسخ می‌دهد، اپ آیفون انتظار دارد از طریق سیگنالینگ CallBridge (`webrtc.signal`) یک offer از «گوشی خط‌دار» بیاید و صدای PCM/Opus را از یک peer WebRTC (ICE + DTLS-SRTP) بگیرد. تماس SIP صدای RTP خودش را دارد. برای شنیدن صدای تماس‌گیرندهٔ واقعی روی آیفون باید یکی از این‌ها پیاده شود:

1. **Media Gateway واقعی (مسیر توصیه‌شده):** یک موتور مثل FreeSWITCH (ماژول `mod_verto` یا `mod_rtc`)، Janus Gateway، یا mediasoup/mediasoup-client به‌جای گوشی خط‌دار در اتاق سیگنالینگ CallBridge ظاهر شود: تماس SIP را Answer کند، RTP را ترمینیت کند، یک `RTCPeerConnection` WebRTC با آیفون بسازد و صدا را ترنسکد/پل کند. این کار نیازمند تغییر معماری سرور (یا یک سرویس جدا) است تا سرور CallBridge سیگنال‌های WebRTC را با آن هماهنگ کند؛ مزیتش این است که حتی به روشن بودن گوشی اندروید هم وابسته نیست.
2. **گوشی اندروید به‌عنوان پل صدا (ساده‌تر ولی ناقص):** اندروید تماس SIP را با یک کتابخانهٔ SIP (مثل Linphone/`pjSIP`/`baresip`) پاسخ دهد و صدای آن را به WebRTC بدهد. در این حالت تماس سیم‌کارت باید در «هنگام مشغولی» فوروارد شود (چون اندروید باید آن را رد کند تا فوروارد شود و خودش هم‌زمان نمی‌تواند زنگ بخورد) و Android با SIP تماس را نگه دارد؛ این هم پیاده‌سازی جداگانه‌ای می‌خواهد و در این مخزن نیست.
3. **جایگزین بدون SIP:** اگر فقط تماس اپ‌به‌اپ می‌خواهید، همان حالت دمو (WebRTC دوطرفه) را نگه دارید؛ تماس سیم‌کارت روی گوشی خط‌دار باقی می‌ماند.

بنابراین هوک HTTP امروز برای این موارد واقعاً کاربردی است: «زنگ زدن به آیفون» به‌عنوان اعلان/تلفن داخلی، تست مسیر CallKit در دستگاه واقعی، و به‌عنوان پایهٔ اتصال یک Media Gateway آینده.

## ۵. زنگ در پس‌زمینه روی iOS

در حالت دمو، اپ آیفون باید باز باشد (یا تماس فعال داشته باشد) تا WebSocket و اتصال به سرور زنده بماند؛ iOS پس از رفتن اپ به پس‌زمینه به آن فرصت محدودی برای شبکه می‌دهد. در نسخهٔ تولیدی:

- زنگ زدن در پس‌زمینه با **PushKit VoIP Push + APNs** انجام می‌شود و اپ باید در `didReceiveIncomingPushWith` تماس را با CallKit گزارش دهد (قوانین App Store).
- سرور Push را اضافه کنید (کلید APNs، توکن دستگاه) و در `startCall` علاوه بر `call.incoming` روی WebSocket، یک VoIP Push به آیفون بفرستید.
- `UIBackgroundModes: voip` در `Info.plist` از قبل هست، ولی بدون PushKit کافی نیست.

## ۶. امنیت و هزینه‌ها

- هوک HTTP با توکن خط احراز هویت می‌شود، ولی خودِ کانال HTTP رمزنگاری ندارد؛ در تولید پشت HTTPS/WSS و Reverse Proxy با محدودیت نرخ اجرا کنید.
- توکن‌ها در حافظهٔ سرور هستند و با ری‌استارت سرور همهٔ اتاق‌ها و توکن‌ها از بین می‌روند (اپ‌ها باید دوباره جفت شوند).
- فورواردینگ اپراتور ممکن است هزینه داشته باشد؛ کدها را با اپراتور خود بسنجید.
- برای تماس بین دو شبکهٔ NAT مختلف (مثلاً اینترنت خانگی و دادهٔ موبایل)، STUN همیشه کافی نیست؛ یک سرور TURN تنظیم کنید: `ICE_SERVERS='[{"urls":["stun:…","turn:…"],"username":"…","credential":"…"}]'`.
