# FS MEDIA

مشغّل فيديو وصوت لأندرويد يعمل على ملفات جهازك، بواجهة عربية وإنجليزية.

| القائمة | المعادل الصوتي | تغيير الصوت | تنسيق الترجمة |
|---|---|---|---|
| <img src="docs/screenshots/menu.jpg" width="200" alt="القائمة الجانبية"> | <img src="docs/screenshots/equalizer.jpg" width="200" alt="المعادل الصوتي"> | <img src="docs/screenshots/voice.jpg" width="200" alt="أنماط الصوت"> | <img src="docs/screenshots/subtitle-style.jpg" width="200" alt="تنسيق الترجمة"> |

## الميزات

**الفيديو**
- نسب عرض متعددة، والتحكم في اتجاه الشاشة، وقفل اللمس.
- سرعة تشغيل جاهزة أو مخصصة.
- نافذة عائمة للفيديو، وتشغيل الفيديو كصوت في الخلفية.
- اختيار المسار الصوتي.

**الترجمة**
- فتح ملف ترجمة، وضبط التوقيت.
- التحكم في حجم الخط ولونه وإطاره.
- تنزيل الترجمات من خادم تضبطه أنت (HTTPS فقط).

**الصوت**
- معادل صوتي بأنماط جاهزة، وتعزيز الجهير، ومحاكي الصوت المحيطي.
- تغيير طبقة الصوت (Pitch) وشخصيته.
- التكرار، والخلط، وتكرار مقطع (A-B).

**المكتبة**
- تصفح المجلدات، والبحث، والترتيب.
- تحديد متعدد، ومشاركة، وإعادة تسمية، وحذف.

## المتطلبات

- للتشغيل: Android 8.0 (API 26) أو أحدث. نسخة CI مبنية لمعالجات `arm64-v8a`.
- المفككات: يبدأ التشغيل بمرمّزات الجهاز (مع dav1d لـ AV1 على `arm64-v8a`)، وإذا فشل مرمّز الجهاز يُعاد بناء المشغّل بمفككات FFmpeg من مكتبة FFMedia3 (`ffmedia3/`) لمسار الفيديو أو الصوت المتعثّر، ومفكك حاويات FFmpeg يقرأ الحاويات التي لا تتعرف عليها مفككات Media3. بدون بناء المكتبات الأصلية يعمل التطبيق بمرمّزات الجهاز فقط.

## البناء من المصدر

تحتاج إلى:
- JDK 21
- Android SDK platform `37.1` و Build Tools `37.0.0`
- NDK `28.2.13676358` و CMake `3.22.1`
- لبناء مكتبات FFmpeg الأصلية: `pkg-config` و`make` و`meson` و`ninja` (لـ libdav1d) — `python3 -m pip install --user meson ninja`

```bash
git clone https://github.com/Heaventheif/mp.git
cd mp
# مرة واحدة: تنزيل مصادر FFmpeg/libdav1d وبناء المكتبات الأصلية (نحو 10 دقائق لكل معمارية)
ffmedia3/scripts/fetch-native-sources.sh
ffmedia3/scripts/build-native.sh --ndk "$ANDROID_HOME/ndk/28.2.13676358" \
  --features "extractor audio video" --with-dav1d
./gradlew :app:assembleDebug
```

بدون خطوة بناء المكتبات الأصلية يُبنى التطبيق ويُشغّل الملفات بمرمّزات الجهاز فقط.

### نسخة الإصدار الموقّعة

اضبط المتغيرات التالية ثم ابنِ:

```bash
export KEYSTORE_PATH=/path/to/release.p12
export KEYSTORE_PASSWORD=...
export KEY_ALIAS=...
export KEY_PASSWORD=...
./gradlew :app:assembleRelease
```

بدون هذه المتغيرات لا تُوقَّع نسخة الإصدار. لا ترفع ملف المفتاح أو كلمات المرور إلى المستودع.

في GitHub Actions، أضف الأسرار `KEYSTORE_BASE64` و`KEYSTORE_PASSWORD` و`KEY_ALIAS` و`KEY_PASSWORD`.

## بنية المشروع

| المجلد | المحتوى |
|---|---|
| `app` | نقطة الدخول وربط الوحدات |
| `feature` | شاشات التطبيق |
| `domain` | منطق الأعمال |
| `data` | التخزين والشبكة |
| `media` | محرك التشغيل ومعالجة الصوت والترجمة |
| `ffmedia3` | مكتبة FFMedia3 المضمّنة: مفككات FFmpeg للصوت والفيديو ومفكك الحاويات |
| `core` | المكونات المشتركة وقاعدة البيانات |

للتحقق من اتجاه الاعتماد بين الوحدات:

```bash
./gradlew checkArchitecture
```

## الخصوصية

انظر [سياسة الخصوصية](PRIVACY.md).

## الرخصة

FS MEDIA برنامج حر مرخّص بموجب [GNU GPL-3.0](LICENSE).

Copyright (C) 2026 Heaventheif

يأتي البرنامج دون أي ضمان. تراخيص المكونات الأخرى في [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)، وسجل التغييرات في [documents/CHANGES.md](documents/CHANGES.md) و[documents/HISTORY.md](documents/HISTORY.md).
