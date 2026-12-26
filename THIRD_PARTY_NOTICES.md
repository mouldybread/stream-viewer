# Third-party notices

## Glassworks esphome-api-android

`app/src/main/java/com/tpn/streamviewer/esphome/EsphomeMdns.kt` is adapted from `EspHomeMdns.kt` in
`libs/esphome-api-android` of https://github.com/GlassworksHQ/glassworks (commit
`7d6474b2ec60dc6a7179a60c7e22e3f26cff02ef`). Its licence:

```
MIT License

Copyright (c) 2026 aguilaair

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

## AndroidX Media3 RTSP

`third_party/media3-exoplayer-rtsp/src/main` is the RTSP module (`libraries/exoplayer_rtsp`) of
https://github.com/androidx/media at tag `1.11.1` (commit
`8c6678b657ede1e7883fc164ef73ed483c7796c3`), with the changes in
`third_party/media3-exoplayer-rtsp/patches/stream-viewer.patch`. Copyright The Android Open Source
Project, licensed under the Apache License, Version 2.0; the full text is in
`third_party/media3-exoplayer-rtsp/LICENSE`. Why the copy exists and when to remove it:
`third_party/media3-exoplayer-rtsp/README.md`.
