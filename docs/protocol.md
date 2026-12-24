# پروتکل سرور CallBridge

سرور یک نقطهٔ WebSocket برای سیگنالینگ و یک هوک HTTP برای تماس‌های ورودی SIP دارد. همهٔ پیام‌ها JSON متنی هستند و فیلد `type` دارند. پیام‌های دودویی پذیرفته نمی‌شوند (`bad_message`).

## آدرس‌ها

| مسیر | متد | توضیح |
| --- | --- | --- |
| `/ws` (یا `/`) | WebSocket | سیگنالینگ جفت‌سازی، تماس و WebRTC |
| `/` | GET | معرفی کوتاه سرویس (JSON) |
| `/health` | GET | `{ ok, name, rooms, uptimeSeconds }` |
| `/api/v1/hooks/call` | POST | زنگ زدن به گیرنده با توکن گوشی خط‌دار (بخش «هوک HTTP») |
| `/api/v1/hooks/call` (preflight) | OPTIONS | CORS برای فراخوانی از مرورگر/اسکریپت |

محدودیت‌ها: حداکثر اندازهٔ هر پیام WebSocket ۲۵۶ کیلوبایت (`MAX_WS_PAYLOAD_BYTES`)، هر سیگنال WebRTC حداکثر ۱۲۸ کیلوبایت در JSON، بدنهٔ HTTP حداکثر ۱۶ کیلوبایت (`MAX_HTTP_BODY_BYTES`).

## نقش‌ها و توکن‌ها

- `line`: گوشی اندرویدِ خط‌دار. اتاق را می‌سازد و توکن `ln_…` می‌گیرد.
- `receiver`: آیفونِ گیرنده. با کد ۶ رقمی وارد اتاق می‌شود و توکن `rc_…` می‌گیرد.

هر اتاق یک کد ۶ رقمی، `roomId` و حداکثر یک `line` و یک `receiver` دارد. توکن‌ها فقط در حافظهٔ سرور نگه داشته می‌شوند و با بسته/منقضی شدن اتاق باطل می‌شوند. اتاق پس از `ROOM_TTL_MINUTES` (پیش‌فرض ۷۲۰ دقیقه = ۱۲ ساعت) بدون فعالیت منقضی می‌شود؛ ساخت اتاق، `resume` و شروع تماس زمان انقضا را تازه می‌کنند.

## جریان جفت‌سازی و اتصال مجدد

```
Android (line)                                Server                                 iPhone (receiver)
     │──── WS connect /ws ──────────────────────▶│                                          │
     │──── {type:"pair.create", deviceName} ────▶│  اتاق + کد ۶ رقمی + توکن ln_…            │
     │◀─── {type:"pair.created", code, roomId,   │                                          │
     │      role:"line", token, expiresAt,       │                                          │
     │      iceServers, peer:null} ──────────────│                                          │
     │                                           │◀─── WS connect /ws ──────────────────────│
     │                                           │◀─── {type:"pair.join", code, deviceName} │
     │◀─── {type:"peer.joined", peer:{…}} ───────│──── {type:"paired", code, roomId,        │
     │                                           │      role:"receiver", token:"rc_…",      │
     │                                           │      iceServers, peer:{line…}, call} ───▶│
```

- `pair.create` فقط روی اتصالی پذیرفته می‌شود که هنوز عضو اتاقی نیست؛ در غیر این صورت `already_paired`.
- `pair.join` کد ۴ تا ۸ رقمی را می‌پذیرد (کد تولیدی سرور ۶ رقمی است). کد نامعتبر/منقضی → `room_not_found`؛ اتاق دارای گیرنده → `room_full`.
- پیام `paired` برای گیرنده فیلدهای `peer` (اطلاعات گوشی خط‌دار) و در صورت وجود تماس فعال `call` را هم دارد. `peer` شامل `{ role, deviceName, online }` است.

### اتصال مجدد (`resume`)

هر دو اپ توکن و کد را ذخیره می‌کنند و پس از قطع شدن WebSocket دوباره وصل می‌شوند:

```
client ──▶ {type:"resume", token:"ln_…" | "rc_…"}
server ──▶ {type:"resumed", code, roomId, role, token, deviceName, expiresAt, iceServers, peer, call}
```

- اگر توکن معتبر نباشد یا اتاق منقضی شده باشد: `error` با کد `invalid_token`.
- اگر اتصال قدیمی همان نقش هنوز باز باشد، بسته می‌شود (کد بستن `4001`، دلیل `replaced`) و اتصال جدید جای آن را می‌گیرد.
- طرف مقابلِ آنلاین پیام `peer.joined` می‌گیرد.
- پس از `resume`، تماس نیمه‌کاره‌ای که در سرور فعال مانده باشد در فیلد `call` گزارش می‌شود؛ صدای WebRTC از قطع اتصال جان سالم به در نمی‌برد و اپ‌ها آن را پایان می‌دهند.

## جریان تماس

```
Android (line)                       Server                              iPhone (receiver)
     │── {type:"call.start",            │                                        │
     │    callId, caller} ─────────────▶│── {type:"call.incoming",               │
     │◀─ {type:"call.ringing",          │    callId, caller, from:"line"} ───────▶│ (CallKit rings)
     │    callId, caller} ──────────────│                                        │
     │                                  │◀─ {type:"call.accept", callId} ────────│ (user answers)
     │◀─ {type:"call.accepted", callId} │                                        │
     │── {type:"webrtc.signal",         │                                        │
     │    callId, signal:{kind:"offer", │── {type:"webrtc.signal",               │
     │    sdp}} ───────────────────────▶│    callId, from:"line", signal} ──────▶│
     │                                  │◀─ {type:"webrtc.signal",               │
     │◀─ {type:"webrtc.signal",         │    callId, from:"receiver",            │
     │    signal:{kind:"answer", sdp}} ─│    signal:{kind:"answer", sdp}} ───────│
     │◀────────────── candidates (both directions) ────────────────────────────▶│
     │═══════════════════════ two-way WebRTC audio (P2P) ═══════════════════════│
```

### پیام‌های کلاینت → سرور

| `type` | فیلدها | مجاز برای | توضیح |
| --- | --- | --- | --- |
| `pair.create` | `deviceName?` | وصل‌نشده به اتاق | ساخت اتاق؛ پاسخ `pair.created` |
| `pair.join` | `code`, `deviceName?` | وصل‌نشده به اتاق | ورود گیرنده؛ پاسخ `paired` |
| `resume` | `token` | وصل‌نشده به اتاق | بازیابی اتصال؛ پاسخ `resumed` |
| `call.start` | `callId?`, `caller?` | فقط `line` | شروع زنگ زدن؛ خطاها به شکل `call.failed` برمی‌گردد |
| `call.accept` | `callId` | فقط `receiver` | پاسخ به تماس در حال زنگ |
| `call.reject` | `callId`, `reason?` | فقط `receiver` | رد تماس؛ به خط `call.rejected` می‌رسد |
| `call.end` | `callId` | هر دو | قطع تماس؛ به طرف مقابل `call.ended` می‌رسد |
| `webrtc.signal` | `callId`, `signal` | هر دو | رلهٔ شفاف سیگنال WebRTC به طرف مقابل |
| `ping` | — | هر دو | پاسخ `pong` |

### پیام‌های سرور → کلاینت

| `type` | فیلدها | گیرنده | توضیح |
| --- | --- | --- | --- |
| `pair.created` | `code, roomId, role:"line", token, deviceName, expiresAt, iceServers, peer:null` | خط | اتاق ساخته شد |
| `paired` | `code, roomId, role:"receiver", token, deviceName, expiresAt, iceServers, peer, call` | گیرنده | ورود موفق به اتاق |
| `resumed` | `code, roomId, role, token, deviceName, expiresAt, iceServers, peer, call` | ادامه‌دهنده | اتصال مجدد موفق |
| `peer.joined` | `peer:{role, deviceName, online}` | طرف مقابل | طرف مقابل آنلاین شد |
| `peer.left` | `peer:{role, deviceName, online:false}` | طرف مقابل | طرف مقابل قطع شد |
| `call.ringing` | `callId, caller` | خط | سرور تماس را پذیرفت و در حال زنگ زدن است |
| `call.incoming` | `callId, caller, from:"line"` | گیرنده | نمایش تماس ورودی (CallKit) |
| `call.accepted` | `callId` | خط | گیرنده پاسخ داد؛ حالا خط باید offer بسازد |
| `call.rejected` | `callId, reason` | خط | گیرنده رد کرد (`declined`) |
| `call.ended` | `callId, reason, by` | طرف مقابل | `reason`: `hangup` (پایان عادی)، `canceled` (خط پیش از پاسخ قطع کرد)، `peer_disconnected` (طرف مقابل از سرور قطع شد) |
| `call.failed` | `callId, reason` | خط | فقط در پاسخ به `call.start`: `receiver_offline` یا `call_in_progress` |
| `webrtc.signal` | `callId, from, signal` | طرف مقابل | سیگنال WebRTC (بدون تغییر) |
| `room.closed` | `reason` | هر دو | `room_expired`، `server_shutdown`؛ سرور سپس سوکت را می‌بندد |
| `error` | `code, message` | درخواست‌کننده | جدول خطاها در پایین |
| `pong` | — | درخواست‌کننده | پاسخ `ping` |

### قواعد تماس

- فقط `line` می‌تواند `call.start` بفرستد (`forbidden`). `call.accept` و `call.reject` فقط از `receiver` پذیرفته می‌شوند (`forbidden`).
- اگر گیرنده آفلاین باشد یا تماس فعالی وجود داشته باشد، `call.start` به‌جای `error` پیام `call.failed` با `reason` متناظر برمی‌گرداند.
- `call.accept` تکراری نادیده گرفته می‌شود؛ `call.reject` یا `call.end` برای تماسی که دیگر وجود ندارد بی‌صدا نادیده گرفته می‌شود.
- `call.end` از سمت خط در حالی که تماس هنوز `ringing` است، برای گیرنده `call.ended` با `reason:"canceled"` می‌فرستد؛ در غیر این صورت `hangup`.
- اگر اتصال WebSocket یک طرف قطع شود، سرور تماس فعال اتاق را می‌بندد و به طرف دیگر `call.ended` با `reason:"peer_disconnected"` و سپس `peer.left` می‌فرستد.
- `webrtc.signal` بدون تماس فعال یا با `callId` نادرست → `error` با کد `no_call`؛ اگر طرف مقابل آنلاین نباشد → `peer_offline`؛ اگر حجم سیگنال بیش از ۱۲۸ کیلوبایت باشد → `signal_too_large`.

### سیگنال‌های WebRTC

سرور محتوای `signal` را باز نمی‌کند؛ فقط اپ‌ها این ساختار را به کار می‌برند:

| `signal.kind` | فیلدها | فرستنده | معنی |
| --- | --- | --- | --- |
| `offer` | `sdp` | `line` (اندروید) | پیشنهاد SDP صوتی؛ پس از دریافت `call.accepted` ساخته می‌شود |
| `answer` | `sdp` | `receiver` (آیفون) | پاسخ SDP؛ آیفون همیشه پاسخ‌دهنده است |
| `candidate` | `candidate`, `sdpMid`, `sdpMLineIndex` | هر دو | کاندید ICE (trickle) |

- تماس صوتی یک‌طرفهٔ سرویس‌دهنده است: اندروید فقط `addTrack` می‌کند و offer می‌سازد؛ آیفون در پاسخ همان track را برمی‌گرداند. هر دو طرف باید حداقل یک `audio` m-line داشته باشند.
- ICE servers از فیلد `iceServers` در پیام‌های `pair.created` / `paired` / `resumed` می‌آید (`[{ urls: ["stun:…"], username?, credential? }]`).
- کاندیدهای دریافتی پیش از تنظیم remote description باید صف شوند (هر دو اپ این کار را می‌کنند).
- کد `callId` پیش‌فرض سرور `c_<uuid>` است و می‌توان از طریق هوک HTTP مقدار دلخواه (حداکثر ۸۰ کاراکتر) داد.

## جدول کدهای خطا (`error.code`)

| کد | HTTP معادل | توضیح |
| --- | --- | --- |
| `bad_json` | 400 | متن پیام JSON معتبر نیست (یا بدنهٔ HTTP JSON نیست) |
| `bad_message` | 400 | پیام شیء JSON با `type` رشته‌ای نیست / سیگنال نامعتبر / پیام دودویی |
| `not_attached` | — | پیام نیازمند عضویت در اتاق پیش از `pair.*`/`resume` آمده |
| `already_paired` | — | `pair.create`/`pair.join`/`resume` روی سوکتی که از قبل عضو اتاق است |
| `room_not_found` | — | کد جفت‌سازی وجود ندارد/منقضی شده یا اتاق از بین رفته |
| `room_full` | — | اتاق قبلاً گیرنده دارد |
| `invalid_token` | 401 | توکن در `resume` معتبر نیست (HTTP: توکن Bearer نامعتبر) |
| `missing_token` | 401 | هدر `Authorization: Bearer …` در هوک وجود ندارد |
| `forbidden` | — | نقش کاربر برای این عمل مجاز نیست |
| `no_call` | — | تماس فعالی با این `callId` وجود ندارد |
| `peer_offline` | — | طرف مقابل به سرور وصل نیست (رلهٔ سیگنال) |
| `signal_too_large` | — | حجم سیگنال WebRTC بیش از ۱۲۸ کیلوبایت |
| `unknown_type` | — | نوع پیام ناشناخته |
| `server_busy` | — | ظرفیت اتاق‌ها پر است (`MAX_ROOMS`) یا کد آزاد پیدا نشد |
| `payload_too_large` | 413 | بدنهٔ HTTP بیش از ۱۶ کیلوبایت |
| `bad_request` | 400 | خطای خواندن درخواست HTTP |
| `room_not_found` | 404 | هوک HTTP: اتاقِ توکن دیگر وجود ندارد |
| `receiver_offline` / `call_in_progress` | 409 | هوک HTTP: گیرنده آفلاین است یا تماس دیگری در جریان است |
| `not_found` | 404 | مسیر HTTP ناشناخته |

## هوک HTTP

```
POST /api/v1/hooks/call
Authorization: Bearer ln_…
Content-Type: application/json

{ "caller": "+982112345678", "callId": "sip-123" }
```

- توکن باید همان توکن `ln_…` گوشی خط‌دار باشد (`rc_…` پذیرفته نمی‌شود → 401).
- پاسخ موفق: `200 { "ok": true, "callId": "…" }` و در همان لحظه `call.incoming` برای آیفون و `call.ringing` برای خط ارسال می‌شود.
- خطاها: `401 { ok:false, error:"missing_token" | "invalid_token" }`، `404 room_not_found`، `409 receiver_offline | call_in_progress`، `400 bad_json`، `413 payload_too_large`.
- `caller` حداکثر ۶۴ کاراکتر (پاک‌سازی می‌شود)، `callId` حداکثر ۸۰ کاراکتر؛ هر دو اختیاری‌اند و `callId` پیش‌فرض `c_<uuid>` است.

## نکات اتصال و امینت

- سرور هر `HEARTBEAT_MS` (پیش‌فرض ۳۰ ثانیه) ping وب‌سوکت می‌فرستد و سوکت‌های بی‌پاسخ را می‌بندد. کلاینت‌ها هم ping دوره‌ای می‌فرستند (اندروید هر ۲۰ ثانیه با OkHttp، آیفون هر ۲۰ ثانیه با `URLSessionWebSocketTask`).
- کد بستن `4000` یعنی اتاق از سوی سرور بسته شد؛ `4001` یعنی اتصال قدیمی با اتصال جدید جایگزین شد.
- این پروتکل احراز هویت کاربر، محدودیت نرخ تلاش برای کد ۶ رقمی، رمزنگاری انتقال یا ذخیره‌سازی پایدار ندارد. برای محیط واقعی از `wss://` پشت Reverse Proxy، محدودیت نرخ، و سرور SIP با احراز هویت استفاده کنید.
