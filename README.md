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
- ترميزات إضافية عبر FFmpeg و dav1d.

## البنية

| المجلد | المحتوى |
|---|---|
| `app` | التطبيق ونقطة الدخول |
| `feature` | الشاشات |
| `domain` | منطق الأعمال |
| `data` | الإعدادات والمكتبة والترجمة عبر الإنترنت |
| `media` | المشغل ومعالجة الصوت والترجمة |
| `core` | المكونات المشتركة وقاعدة البيانات |
| `ffmedia3` | مصدر FFMedia3 (JNI) وسكربتات البناء |
| `local-maven` | مكتبات AAR محلية |
| `Tests` | الاختبارات |

## البناء

### GitHub Actions

شغّل **Build signed APK** يدوياً. في job واحدة: يبني `.so` ثم `AAR` ثم `APK` ويوقعه (arm64-v8a فقط).

الأسرار المطلوبة: `KEYSTORE_BASE64` و `KEYSTORE_PASSWORD` و `KEY_ALIAS` و `KEY_PASSWORD`.

المخرجات: `signed-apk` و `ffmedia3-aar` و `ffmedia3-so`.

### محلياً (Linux)

المتطلبات: JDK 21، وAndroid SDK 37.1، وNDK 28.2.13676358، وCMake 3.22.1، وMeson، وNinja.

```bash
# Fetch sources and build the native libraries
bash ffmedia3/scripts/fetch-native-sources.sh
bash ffmedia3/scripts/build-native.sh --features "extractor audio video" --with-dav1d --abis arm64-v8a
# Build the app
./gradlew -PabiOnly=arm64-v8a :app:assembleRelease
```

إذا وُجد `local-maven/io/ffmedia3` استُخدمت ملفات AAR بدل المصدر، فاحذفه بعد تعديل `ffmedia3/`.

## المكتبات الخارجية

| المكتبة | الإصدار | الرخصة |
|---|---|---|
| Media3 | 1.11.1 | Apache-2.0 |
| Compose BOM | 2026.12.00 | Apache-2.0 |
| Room | 2.8.5 | Apache-2.0 |
| DataStore | 1.3.0 | Apache-2.0 |
| Kotlin / Coroutines | 2.3.21 / 1.11.0 | Apache-2.0 |
| Guava | 33.8.0 | Apache-2.0 |
| FFMedia3 | 0.2.0 | Apache-2.0 |
| FFmpeg | 9.0.3 | LGPL-2.1-or-later |
| dav1d | 1.6.0 | BSD-2-Clause |
| Signalsmith Stretch/Linear | مضمّنة | MIT |

## الرخصة

Apache-2.0 — انظر `LICENSE`. المكتبات الخارجية تبقى على رخصها المذكورة أعلاه.
