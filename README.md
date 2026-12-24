# CallBridge — پل تماس بین گوشی خط‌دار اندروید و آیفون

[![Server](https://github.com/Parsatech0/call-bridge/actions/workflows/server.yml/badge.svg)](https://github.com/Parsatech0/call-bridge/actions/workflows/server.yml)
[![Android](https://github.com/Parsatech0/call-bridge/actions/workflows/android.yml/badge.svg)](https://github.com/Parsatech0/call-bridge/actions/workflows/android.yml)
[![iOS](https://github.com/Parsatech0/call-bridge/actions/workflows/ios.yml/badge.svg)](https://github.com/Parsatech0/call-bridge/actions/workflows/ios.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

**دو اپ، یک سرور:** اندرویدِ «خط‌دار» (دارای سیم‌کارت) و آیفونِ «گیرنده» (بدون سیم‌کارت، فقط اینترنت) از طریق یک سرور کوچک Node.js به هم جفت می‌شوند. در حالت دمو، اندروید زنگ خوردن خط را شبیه‌سازی می‌کند، آیفون با صفحهٔ تماس ورودی بومی iOS (CallKit) زنگ می‌خورد و پس از پاسخ، یک مکالمهٔ صوتی دوطرفهٔ **WebRTC** بین دو گوشی برقرار می‌شود. سرور همچنین یک هوک HTTP احراز هویت‌شده برای زنگ زدن به گیرنده دارد تا مسیر واقعی SIP/تلفن گویا روی آن سوار شود.

> **خلاصهٔ صادقانه:** iOS به هیچ اپی اجازه نمی‌دهد تماس سیم‌کارتی را مستقیماً بگیرد. این مخزن «دموی کامل با صدای WebRTC» + «نیمهٔ زنگ زدنِ مسیر واقعی با SIP» را پیاده کرده است. مسیر **صدای تماس‌گیرندهٔ واقعی PSTN ↔ آیفون** به یک Media Gateway بین SIP و WebRTC نیاز دارد که در این مخزن نیست؛ جزئیات و گزینه‌ها در [`sip/README.md`](sip/README.md).

## خروجی‌های آماده: APK اندروید و IPA آیفون

هر دو خروجی به‌صورت خودکار توسط GitHub Actions ساخته می‌شوند و در بخش [**Releases**](https://github.com/Parsatech0/call-bridge/releases/latest) قابل دانلود هستند:

| فایل | اپ | توضیح |
| --- | --- | --- |
| `CallBridge-line-debug.apk` | اندروید (گوشی خط‌دار) | APK دیباگ و **امضاشده با کلید دیباگ**؛ روی گوشی اندروید ۱۰ (API 29) یا بالاتر با اجازهٔ «نصب از منابع ناشناس» نصب می‌شود. [دانلود مستقیم](https://github.com/Parsatech0/call-bridge/releases/latest/download/CallBridge-line-debug.apk) |
| `CallBridge-receiver-unsigned.ipa` | آیفون (گیرنده) | IPA **بدون امضا** (ساخت Release برای دستگاه واقعی iOS). [دانلود مستقیم](https://github.com/Parsatech0/call-bridge/releases/latest/download/CallBridge-receiver-unsigned.ipa) |

> **مهم دربارهٔ IPA:** اپل اجازهٔ نصب اپ بدون امضای معتبر را روی آیفون نمی‌دهد؛ این IPA به‌تنهایی و بدون مرحلهٔ امضا نصب نمی‌شود. باید آن را با Apple ID یا گواهی توسعهٔ خودتان **re-sign** کنید:
>
> - **Sideloadly** (روی ویندوز/مک) یا **AltStore / SideStore**: فایل IPA را بدهید و با Apple ID خودتان (حتی حساب رایگان) امضا و نصب کنید؛ با حساب رایگان هر ۷ روز باید تمدید شود.
> - **Xcode**: پوشهٔ `ios/` را با `xcodegen generate` باز کنید، در Signing & Capabilities تیم خود را انتخاب کنید و روی آیفون Run بزنید.
> - با حساب **Apple Developer پولی** می‌توانید اپ را با TestFlight یا ادهاک توزیع کنید.
>
> CI مخزن به گواهی/پروفایل امضای شما دسترسی ندارد، بنابراین فقط IPA بدون امضا می‌سازد. اگر بخواهید، می‌توانید مراحل امضا را با Secretهای خودتان در Actions اضافه کنید.
>
> artifactهای خام هر بیلد هم در تب **Actions** همان workflow (بخش Artifacts) در دسترس‌اند.

برای ساخت دستی IPA بدون امضا (روی macOS):

```bash
cd ios && xcodegen generate
xcodebuild -project CallBridgeReceiver.xcodeproj -scheme CallBridgeReceiver \
  -configuration Release -sdk iphoneos -destination 'generic/platform=iOS' \
  -archivePath "$PWD/build/CallBridgeReceiver.xcarchive" \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO archive
mkdir -p build/ipa/Payload && cp -R build/CallBridgeReceiver.xcarchive/Products/Applications/CallBridgeReceiver.app build/ipa/Payload/
(cd build/ipa && zip -qry ../CallBridge-receiver-unsigned.ipa Payload)
```

---

## چه چیزی در این مخزن است؟

```
call-bridge/
├── server/                  سرور Node.js (فقط وابستگی ws): جفت‌سازی، تماس، رلهٔ WebRTC، هوک HTTP
│   ├── src/{index,server,bridge,config,util}.js
│   ├── test/bridge.test.js  تست‌های خودکار (node:test + WebSocket واقعی)
│   ├── Dockerfile
│   └── .env.example
├── android/                 اپ گوشی خط‌دار (Kotlin + Jetpack Compose + stream-webrtc-android)
│   └── app/src/main/java/ir/callbridge/line/
│       ├── MainActivity.kt / Ui.kt      رابط کاربری فارسی راست‌به‌چپ
│       ├── CallBridgeController.kt      جفت‌سازی، ماشین حالت تماس، اتصال مجدد
│       ├── WebRtcClient.kt              صوتی WebRTC (offer دهنده)
│       ├── SignalingClient.kt           WebSocket با OkHttp
│       └── LineCallScreeningService.kt  کمک‌کنندهٔ «حالت واقعی»: رد خودکار تماس سلولی
├── ios/                     اپ گیرنده (SwiftUI + CallKit + WebRTC.framework از stasel/WebRTC)
│   ├── project.yml          پروژهٔ XcodeGen (نسخهٔ WebRTC: 159.0.0)
│   └── CallBridgeReceiver/
│       ├── CallBridgeApp.swift / ContentView.swift   رابط کاربری فارسی راست‌به‌چپ
│       ├── AppModel.swift            جفت‌سازی، تماس، اتصال مجدد
│       ├── CallManager.swift         CallKit + فعال‌سازی دستی صدا (RTCAudioSession)
│       ├── WebRTCClient.swift        صوتی WebRTC (answer دهنده)
│       └── SignalingClient.swift     WebSocket با URLSessionWebSocketTask
├── docs/protocol.md         مشخصات کامل پروتکل (پیام‌ها، خطاها، هوک HTTP)
├── sip/README.md            فورواردینگ اپراتور، کدهای MMI، هوک SIP، Media Gateway
└── .github/workflows/       CI: تست سرور، ساخت APK، ساخت IPA بدون امضا، انتشار در Releases
```

## معماری

```
┌──────────────────────────┐        ┌───────────────────────────────┐        ┌──────────────────────────┐
│  اندروید (خط‌دار)          │        │  سرور CallBridge (Node.js)     │        │  آیفون (گیرنده)            │
│  SIM / خط واقعی           │        │                               │        │  بدون SIM، فقط اینترنت     │
│                          │  WSS   │  /ws  ← جفت‌سازی + تماس + رله   │  WSS   │                          │
│  CallBridgeController ◀──┼───────▶│        سیگنال WebRTC          │◀───────┼──▶ SignalingClient       │
│  WebRtcClient (offer)    │        │  /api/v1/hooks/call (هوک HTTP) │        │  CallKit (زنگ بومی iOS)   │
│  WebRtcClient.audio      │        │  حافظه: اتاق‌ها، توکن‌ها        │        │  WebRTCClient (answer)    │
└────────────┬─────────────┘        └──────────────▲────────────────┘        └────────────┬─────────────┘
             │                                     │                                      │
             │             SIP / PBX / اپراتور ────┘ (فوروارد تماس، هوک)                    │
             │                                                                             │
             └────────────────── WebRTC صوتی دوطرفه (ICE/STUN، P2P) ───────────────────────┘
```

- **جفت‌سازی:** اندروید به سرور وصل می‌شود و `pair.create` می‌فرستد → کد ۶ رقمی + توکن `ln_…` می‌گیرد. آیفون با همان کد `pair.join` می‌فرستد → توکن `rc_…` می‌گیرد. هر دو توکن را ذخیره می‌کنند تا پس از قطعی، با `resume` به همان اتاق برگردند.
- **تماس:** اندروید `call.start` می‌فرستد → سرور به آیفون `call.incoming` می‌دهد → آیفون با CallKit زنگ می‌خورد → پاسخ کاربر `call.accept` → سرور به اندروید `call.accepted` می‌دهد → اندروید offer می‌سازد و از طریق `webrtc.signal` می‌فرستد → آیفون answer می‌دهد → تبادل کاندیدهای ICE → صدای دوطرفه.
- **هوک HTTP:** هر کسی که توکن `ln_…` خط را داشته باشد (مثلاً سرور SIP شما) می‌تواند با `POST /api/v1/hooks/call` همان زنگ را روی آیفون ایجاد کند.

جزئیات کامل پیام‌ها و کدهای خطا: [`docs/protocol.md`](docs/protocol.md).

## پیش‌نیازها

- **سرور:** Node.js 20 یا بالاتر (CI با Node 22) — تنها وابستگی npm بستهٔ `ws` است.
- **اندروید:** Android Studio (یا Gradle 8.9+ و JDK 17)، Android SDK Platform 35 و Build-Tools 35.0.0، دستگاه/شبیه‌ساز Android 10 (API 29) یا بالاتر.
- **آیفون:** macOS با Xcode 15+، ابزار [XcodeGen](https://github.com/yonaskolb/XcodeGen) (`brew install xcodegen`)، شبیه‌ساز iOS 15+ یا آیفون واقعی. وابستگی WebRTC به‌صورت خودکار از Swift Package Manager گرفته می‌شود (`stasel/WebRTC` نسخهٔ `159.0.0`).
- **شبکه:** برای دمو در یک شبکهٔ محلی کافی است؛ برای دو شبکهٔ NAT متفاوت یک سرور TURN تنظیم کنید (پایین‌تر).

## شروع سریع (حالت دمو)

### ۱) اجرای سرور

```bash
cd server
npm ci
npm start
# یا برای توسعه: npm run dev
```

سرور روی `0.0.0.0:8787` گوش می‌دهد. بررسی سلامت:

```bash
curl http://127.0.0.1:8787/health
# {"ok":true,"name":"call-bridge","rooms":0,"uptimeSeconds":1}
```

تست‌ها:

```bash
cd server && npm test   # ۱۱ تست: جفت‌سازی، خطاها، تماس دمو، رد/لغو، قطع و برگشت، هوک HTTP و ...
```

متغیرهای محیطی (نمونه در `server/.env.example`):

| متغیر | پیش‌فرض | توضیح |
| --- | --- | --- |
| `PORT` | `8787` | پورت سرور |
| `HOST` | `0.0.0.0` | آدرس bind |
| `ROOM_TTL_MINUTES` | `720` | عمر اتاق بدون فعالیت (دقیقه) |
| `MAX_ROOMS` | `500` | حداکثر اتاق‌های هم‌زمان |
| `HEARTBEAT_MS` | `30000` | فاصلهٔ ping وب‌سوکت سرور |
| `MAX_WS_PAYLOAD_BYTES` | `262144` | حداکثر اندازهٔ پیام WebSocket |
| `MAX_HTTP_BODY_BYTES` | `16384` | حداکثر بدنهٔ HTTP هوک |
| `ICE_SERVERS` | `stun:stun.l.google.com:19302` | لیست URL با کاما یا آرایهٔ JSON با `username`/`credential` برای TURN |

اجرا با Docker:

```bash
docker build -t call-bridge-server ./server
docker run --rm -p 8787:8787 --env-file server/.env call-bridge-server
```

### ۲) ساخت و نصب اپ اندروید (گوشی خط‌دار)

- **Android Studio:** پوشهٔ `android/` را باز کنید (JDK 17 را انتخاب کنید)، بگذارید Gradle Sync تمام شود و روی دستگاه/شبیه‌ساز Run بزنید.
- **خط فرمان:** با Gradle 8.9+ و `JAVA_HOME` روی JDK 17:

  ```bash
  gradle -p android assembleDebug
  # خروجی: android/app/build/outputs/apk/debug/app-debug.apk
  ```

  (فایل wrapper گرادل در مخزن نیست؛ CI از `gradle/actions/setup-gradle` با نسخهٔ 8.11.1 استفاده می‌کند. می‌توانید با `gradle wrapper --gradle-version 8.11.1` هم wrapper بسازید.)

- در اپ، آدرس سرور را Enter کنید: برای **شبیه‌ساز اندروید** مقدار پیش‌فرض `ws://10.0.2.2:8787/ws` درست است؛ روی **گوشی واقعی** IP کامپیوترِ سرور را بگذارید، مثلاً `ws://192.168.1.10:8787/ws`، و «ذخیره و اتصال» را بزنید.
- یک کد ۶ رقمی نمایش داده می‌شود.

### ۳) ساخت و اجرای اپ آیفون (گیرنده)

```bash
cd ios
xcodegen generate
open CallBridgeReceiver.xcodeproj
```

- در Xcode یک شبیه‌ساز iPhone انتخاب کنید و Run بزنید. آدرس سرور پیش‌فرض `ws://127.0.0.1:8787/ws` است که برای شبیه‌ساز (روی همان مک) درست است.
- برای **آیفون واقعی** در Xcode در بخش Signing & Capabilities تیم توسعهٔ خود را انتخاب کنید (`DEVELOPMENT_TEAM`) و در اپ آدرس `ws://<IP-کامپیوتر-سرور>:8787/ws` را وارد کنید.
- اگر از خط فرمان می‌سازید (مثلاً روی CI):

  ```bash
  xcodebuild -project CallBridgeReceiver.xcodeproj -scheme CallBridgeReceiver \
    -configuration Debug -sdk iphonesimulator \
    -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
  ```

### ۴) آزمایش تماس

1. اپ اندروید را باز کنید و به سرور وصل شوید؛ کد ۶ رقمی را ببینید.
2. اپ آیفون را باز کنید، همان کد را وارد کنید و «اتصال به گوشی خط‌دار» را بزنید. هر دو اپ باید «جفت‌سازی فعال / آنلاین» را نشان دهند.
3. در اپ اندروید دکمهٔ **«شبیه‌سازی زنگ خط»** را بزنید (می‌توانید شمارهٔ تماس‌گیرنده را هم عوض کنید).
4. آیفون با صفحهٔ تماس ورودی iOS زنگ می‌خورد. Answer را بزنید (یا Decline برای تست رد تماس).
5. چند ثانیه بعد صدای دوطرفه برقرار می‌شود؛ اندروید زمان تماس و دکمهٔ بی‌صدا/قطع، و آیفون هم زمان تماس و کنترل‌ها را نشان می‌دهد. بلندگو/میکروفون را با یک تماس واقعی یا پخش موسیقی کنار گوشی تست کنید.

> در شبیه‌ساز iOS، CallKit و مسیر صدا را حتماً در کنار یک شبیه‌ساز/گوشی اندروید امتحان کنید؛ شبیه‌سازها میکروفون سیستم را به اشتراک می‌گذارند. برای نتیجهٔ مطمئن، دو دستگاه واقعی در یک شبکهٔ Wi‑Fi توصیه می‌شود.

## حالت واقعی با خط SIM و SIP

خلاصه: آیفون نمی‌تواند تماس سیم‌کارتی را بگیرد، پس تماس‌های خط باید با **فورواردینگ اپراتور** به یک شمارهٔ SIP بروند و سرور SIP با هوک HTTP به CallBridge بگوید آیفون را زنگ بزند.

1. **فورواردینگ:** کد MMI مثل `**67*<شماره SIP>#` (هنگام مشغولی) یا `**21*<شماره SIP>#` (همیشه) را در گوشی خط‌دار بگیرید.
2. **کمک‌کنندهٔ اندروید:** در اپ اندروید «رد خودکار تماس ورودی» را روشن و نقش Call Screening را فعال کنید؛ `LineCallScreeningService` تماس سلولی را رد می‌کند تا فورواردینگ «مشغول» فعال شود.
3. **هوک HTTP:** سرور SIP شما با توکن `ln_…` خط، `POST /api/v1/hooks/call` را صدا می‌زند و آیفون زنگ می‌خورد:

   ```bash
   curl -X POST http://SERVER:8787/api/v1/hooks/call \
     -H "Authorization: Bearer ln_…" -H "Content-Type: application/json" \
     -d '{"caller":"+982112345678"}'
   ```

4. **صدا:** برای شنیدن صدای تماس‌گیرندهٔ واقعی روی آیفون، یک Media Gateway بین SIP (RTP) و WebRTC (ICE/DTLS-SRTP) لازم است که در این مخزن نیست. گزینه‌ها (FreeSWITCH/Janus/mediasoup یا پل SIP روی خود اندروید) و یک آداپتور نمونه در [`sip/README.md`](sip/README.md) توضیح داده شده‌اند.

## محدودیت‌ها (خواندنش لازم است)

- **آیفون تماس سیم‌کارتی را نمی‌گیرد:** نه CallKit و نه هیچ API دیگری در iOS اجازهٔ دسترسی/انتقال تماس سلولی به اپ ثالث را نمی‌دهد. راه‌حل، فورواردینگ اپراتور به SIP است.
- **زنگ در پس‌زمینه (دمو):** اتصال WebSocket در پس‌زمینهٔ iOS زنده نمی‌ماند؛ در حالت دمو اپ آیفون باید باز باشد یا در تماس فعال باشد. زنگ واقعی در پس‌زمینه به **PushKit/APNs** نیاز دارد که پیاده نشده است (سرور push ندارد).
- **صدا با SIP واقعی:** هوک HTTP فقط زنگ زدن را انجام می‌دهد؛ پل صدای SIP↔WebRTC جزو این مخزن نیست.
- **ذخیره‌سازی:** سرور کاملاً در حافظه است (اتاق‌ها و توکن‌ها)؛ با ری‌استارت سرور همهٔ جفت‌سازی‌ها از بین می‌رود و اپ‌ها باید دوباره جفت شوند (اپ‌ها خطای `invalid_token` را مدیریت و جفت‌سازی جدید را شروع می‌کنند).
- **NAT/TURN:** پیش‌فرض فقط STUN است. بین دو شبکهٔ NAT سخت‌گیرانه (مثلاً دادهٔ موبایل) ممکن است صدا برقرار نشود؛ `ICE_SERVERS` را با TURN تنظیم کنید.
- **کد جفت‌سازی ۶ رقمی:** محدودیت نرخ تلاش روی `pair.join` وجود ندارد؛ برای استقرار عمومی محدودیت نرخ در Reverse Proxy یا کد سرور اضافه کنید.
- **Android 10+:** `minSdk` 29 است. قابلیت رد خودکار تماس به نقش Call Screening اندروید 10+ نیاز دارد و رفتار آن روی برخی گوشی‌های OEM متفاوت است.
- **تست‌شده:** ۱۱ تست سرور به‌صورت محلی و در CI اجرا و پاس شده‌اند؛ APK دیباگ اندروید در CI (و به‌صورت محلی) ساخته شده و IPA بدون امضای iOS هم در CI روی macOS ساخته شده و در Releases پیوست شده است. با این حال تست روی دستگاه واقعی و صدای end-to-end به‌صورت خودکار انجام نمی‌شود؛ اگر مشکلی در ساخت/اجرا دیدید Issue باز کنید.

## امنیت و استقرار

- در محیط واقعی حتماً پشت **HTTPS/WSS** (مثلاً Caddy/Nginx/Cloudflare Tunnel) قرار دهید؛ `ws://` فقط برای شبکهٔ محلی و دمو است. در آیفون `Info.plist` در حال حاضر `NSAllowsArbitraryLoads` برای `ws://` دارد؛ در تولید آن را بردارید و از `wss://` استفاده کنید. اندروید نیز `usesCleartextTraffic` را برای دامنهٔ `wss` محدود کنید.
- توکن‌های `ln_…`/`rc_…` راز هستند: آن‌ها را در کد کلاینت منتشر نکنید و هوک را فقط از شبکهٔ داخلی/PBX صدا بزنید.
- `ICE_SERVERS` می‌تواند شامل اعتبارنامهٔ TURN باشد؛ مقادیر را از طریق متغیر محیطی بدهید نه در کد.
- اتاق‌های بلااستفاده پس از ۱۲ ساعت منقضی می‌شوند و سقف ۵۰۰ اتاق هم‌زمان (`MAX_ROOMS`) جلوی پر شدن حافظه را می‌گیرد.
- کد را می‌توانید با نصب یک سرور SIP (`FreeSWITCH`/`Asterisk`/`Kamailio`) و یک Media Gateway به فراخوانی واقعی PSTN وصل کنید؛ فقط احراز هویت و TLS آن سرویس‌ها را جدی بگیرید.

## توسعه و CI

| Workflow | چه می‌کند |
| --- | --- |
| `.github/workflows/server.yml` | روی Node 22: `npm ci` و `npm test` در `server/` |
| `.github/workflows/android.yml` | روی Ubuntu با JDK 17 و Gradle 8.11.1: `gradle -p android assembleDebug` و آپلود APK به‌عنوان artifact |
| `.github/workflows/ios.yml` | روی macOS: نصب XcodeGen، `xcodegen generate`، آرشیو بدون امضا برای دستگاه واقعی iOS و آپلود artifact با نام `callbridge-receiver-unsigned-ipa` |
| `.github/workflows/release.yml` | با پوش تگ `v*` (یا اجرای دستی): ساخت APK و IPA بدون امضا و پیوست هر دو به GitHub Release |

پروتکل را در [`docs/protocol.md`](docs/protocol.md) ببینید. مشارکت‌ها و Issueها خوش‌آمدند.

## لایسنس

[MIT](LICENSE) © 2026 Parsatech0
