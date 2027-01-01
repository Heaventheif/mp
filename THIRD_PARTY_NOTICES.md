# مكونات الطرف الثالث

| المكوّن | الرخصة |
|---|---|
| AndroidX و Media3 و Compose | Apache-2.0 |
| FFmpeg (libavcodec, libavformat, libavutil, libswresample, libswscale) — عبر nextffmpeg | LGPL-2.1-or-later (النص الكامل في التطبيق) |
| nextffmpeg (غلاف Kotlin/JNI) | غير مذكورة في المصدر المزوَّد (لا ملف رخصة) |
| dav1d | BSD-2-Clause |
| libass 0.17.5 (تُبنى مع حزمة `pack-full` ولا يستخدمها التطبيق حالياً) | ISC |
| FreeType / HarfBuzz / FriBidi (تبنى مع libass) | FreeType License (FTL) / MIT-style / LGPL-2.1-or-later |
| Signalsmith Stretch / Linear | MIT (النصان أدناه) |

## FFmpeg و nextffmpeg

مكتبات FFmpeg مشتركة (`libavcodec.so`, `libavformat.so`, `libavutil.so`, `libswresample.so`,
`libswscale.so`) تُحمَّل كملفات منفصلة يمكن استبدالها أو إعادة ربطها، وهذا يحقق شرط LGPL للإعادة
الربط. نص رخصة LGPL-2.1 الكامل مضمَّن في التطبيق ويُعرض من شاشة «حول التطبيق»
(`feature/about/src/main/res/raw/lgpl21_ffmpeg_license.txt`). يُعاد بناء الإعداد المحدد من
`nextffmpeg/native/build.sh` (FFmpeg 9.0.1 مع `--disable-everything` وقوائم مفككات ملفات
`nextffmpeg/native/profiles/*.conf`). المصدر المزوَّد لـ nextffmpeg لا يتضمن ملف رخصة للمكتبة
نفسها؛ راجع مستودع المشروع لشروطها.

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
