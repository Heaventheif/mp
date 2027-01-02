# FS MEDIA

مشغل فيديو وصوت محلي لأندرويد (Kotlin و Jetpack Compose و Media3).

- الإصدار: 1.8.4 — المعرّف: `app.player`
- Android 8.0 (API 26) فأحدث
- الواجهة: العربية والإنجليزية

## المزايا

- مكتبة ملفات مع بحث وفرز ومشاركة وحذف، وسجل تشغيل.
- تشغيل في الخلفية ونافذة عائمة.
- سرعة التشغيل، تكرار A-B، معادل صوتي، تغيير طبقة الصوت ومؤثرات الصوت.
- ترجمات مدمجة وخارجية، ضبط التوقيت والمظهر، وبحث عبر الإنترنت (يتطلب خادماً خاصاً عبر HTTPS).
- تحويل الصوت غير المدعوم تلقائياً.
- فك AV1 عبر dav1d، وبقية الترميزات بمفككات الجهاز.
- فك ما لا يدعمه Media3 أو مشغّل النظام عبر NextFFmpeg (FFmpeg 9): صوت WMA وRealAudio وMonkey's Audio وTAK وShorten وDSD (dsf) وAC-3/E-AC-3/DTS الخام وAIFF/AU/VOC/CAF، وفيديو WMV3/VC-1 وRealVideo (rm/rmvb) وFFV1 والحزم MXF وY4M وH.264/H.265 الخام، وترجمات ASS/SSA مدمجة وخارجية عبر libass. تبقى مفككات الجهاز هي الخيار الأول، ويُستخدم FFmpeg عند عدم دعم الترميز أو فشل المفكك.

## البنية

| المجلد | المحتوى |
|---|---|
| `app` | التطبيق ونقطة الدخول |
| `feature` | الشاشات |
| `domain` | منطق الأعمال |
| `data` | الإعدادات والمكتبة والترجمة عبر الإنترنت |
| `media` | المشغل ومعالجة الصوت والترجمة |
| `core` | المكونات المشتركة وقاعدة البيانات |
| `local-maven` | مفكك AV1 (AAR) |
| `nextffmpeg` | مكتبة NextFFmpeg: مفككات FFmpeg ومستخرج الحزم (وحدات `core` و`pack-full` وبناء `native/`) |
| `Tests` | الاختبارات |

## البناء

### GitHub Actions

شغّل **Build signed APK** يدوياً (arm64-v8a فقط). تبني السيرفرة مكتبات FFmpeg الأصلية (NextFFmpeg) قبل تجميع التطبيق، ويستغرق البناء نحو ٣٠ دقيقة.

الأسرار المطلوبة: `KEYSTORE_BASE64` و `KEYSTORE_PASSWORD` و `KEY_ALIAS` و `KEY_PASSWORD`.

المخرجات: `signed-apk`.

### محلياً (Linux)

المتطلبات: JDK 21، وAndroid SDK 37.1، وNDK 28.2.13676358، وCMake 3.22.1، ولبناء مكتبات FFmpeg: make وcurl وpkg-config وpython3 وmeson وninja.

```bash
./gradlew nativeBuild -PabiOnly=arm64-v8a          # مرة واحدة: يبني FFmpeg وdav1d وlibass
./gradlew -PabiOnly=arm64-v8a :app:assembleRelease
```

بدون `nativeBuild` يُبنى التطبيق أيضاً ويستخدم مفككات الجهاز وdav1d فقط (لا يتوفر فك FFmpeg).

## المكتبات الخارجية

| المكتبة | الإصدار | الرخصة |
|---|---|---|
| Media3 | 1.11.1 | Apache-2.0 |
| Compose BOM | 2026.12.00 | Apache-2.0 |
| Room | 2.8.5 | Apache-2.0 |
| DataStore | 1.3.0 | Apache-2.0 |
| Kotlin / Coroutines | 2.3.21 / 1.11.0 | Apache-2.0 |
| Guava | 33.8.0 | Apache-2.0 |
| dav1d | 1.6.0 (مفكك AV1 من Media3) و1.5.1 (داخل NextFFmpeg) | BSD-2-Clause |
| NextFFmpeg: FFmpeg | 9.0.1 | LGPL-2.1 أو أحدث |
| NextFFmpeg: libass | 0.17.5 | ISC |
| NextFFmpeg: FreeType | 2.14.1 | FreeType License (FTL) / GPL-2.0 |
| NextFFmpeg: FriBidi | 1.0.16 | LGPL-2.1 أو أحدث |
| NextFFmpeg: HarfBuzz | 14.4.0 | رخصة HarfBuzz الشبيهة بـ MIT |
| Signalsmith Stretch/Linear | مضمّنة | MIT |

## الصيغ غير المدعومة

- `.pcm` الخام بلا ترويسة: يحتاج معدل العينة وعدد القنوات، وهي غير مذكورة في الملف.
- `.dff` (DSDIFF): لا يحتوي FFmpeg 9 على قارئ لها (يدعم `.dsf` فقط).
- `.mid` و`.midi`: لا يحتوي FFmpeg على مفكك لصوت MIDI.

## الرخصة

Apache-2.0 — انظر `LICENSE`. المكتبات الخارجية تبقى على رخصها المذكورة أعلاه.
