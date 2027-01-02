# مكونات الطرف الثالث

| المكوّن | الرخصة |
|---|---|
| AndroidX و Media3 و Compose | Apache-2.0 |
| FFmpeg (libavcodec, libavformat, libavutil, libswresample, libswscale) — عبر FFMedia3 | LGPL-2.1-or-later (النص الكامل في التطبيق) |
| FFMedia3 (غلاف Kotlin/JNI) | Apache-2.0 |
| dav1d | BSD-2-Clause |
| Signalsmith Stretch / Linear | MIT (النصان أدناه) |

## FFmpeg و FFMedia3

مكتبات FFmpeg المشتركة (`libffmedia3_extractor.so`, `libffmedia3_audio.so`, `libffmedia3_video.so`)
تُحمَّل كملفات منفصلة يمكن استبدالها أو إعادة ربطها، وهذا يحقق شرط LGPL للإعادة الربط.
نص رخصة LGPL-2.1 الكامل مضمَّن في التطبيق ويُعرض من شاشة «حول التطبيق»
(`feature/about/src/main/res/raw/lgpl21_ffmpeg_license.txt`). إشعار FFMedia3 الكامل — مع
قائمة المكوّنات وإصداراتها — في `ffmedia3/NOTICE`، وتُستعاد مصادر إعداد FFmpeg نفسه عبر
`ffmedia3/scripts/fetch-native-sources.sh` و`ffmedia3/scripts/build-native.sh` (لا مكونات GPL
أو nonfree).

## Signalsmith Stretch

```
MIT License

Copyright (c) 2022 Geraint Luff / Signalsmith Audio Ltd.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Signalsmith Linear

```
MIT License

Copyright (c) 2025 Signalsmith Audio

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
