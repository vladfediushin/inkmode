# Inkmode — licences

The app is free software under the **GNU Affero General Public License 3.0** (`LICENSE`).
Copyright © 2026 Vlad Fediushin.

The app contains no proprietary code: everything it is built with is listed below.

## What the app is built with

| Component | Licence | Notes |
| --- | --- | --- |
| MuPDF (`com.artifex.mupdf:fitz`) | AGPL 3.0 | The PDF engine; the reason the app is AGPL. © Artifex Software. |
| DjVuLibre 3.5.28 (`android/core-fixed/src/main/cpp/djvulibre`) | GPL 2.0 or later | The DjVu engine, built from source with our `config.h`; `atomic.cpp` is MIT. GPL 2.0+ combines with AGPL 3.0. |
| IJG libjpeg 9f (`android/core-fixed/src/main/cpp/libjpeg`, decoding part) | IJG licence (permissive) | Decodes the JPEG layers some DjVu pages have. "This software is based in part on the work of the Independent JPEG Group." |
| AndroidX, Jetpack Compose, Room, Kotlin, kotlinx.coroutines | Apache 2.0 | Compatible with AGPL 3.0. |
| jsoup | MIT | |
| juniversalchardet | MPL 1.1 / GPL 2.0 / LGPL 2.1 | Used under LGPL 2.1, which is compatible with AGPL 3.0. |
| Literata, Source Sans 3 | SIL Open Font License 1.1 | Bundled fonts. |
