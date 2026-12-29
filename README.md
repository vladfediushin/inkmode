# Inkmode

An Android e-book reader for reading without distractions. While a book is open, the phone
stays quiet, and a stray touch doesn't turn the page or open the menu.

**[Google Play](https://play.google.com/store/apps/details?id=app.inkmode)** ·
**[APK in Releases](../../releases)** · Android 10 or newer · version 0.10, public beta

<p>
  <img src="docs/screenshots/reading.jpg" width="400" alt="Reading mode: a page in the paper and night tones, and a scanned PDF in landscape">
  <img src="docs/screenshots/controls.jpg" width="400" alt="Controls: tap zones over the page with the hold-to-exit button, the zone editor, and the appearance settings">
</p>

- **Do Not Disturb while you read.** It comes on when the page opens and goes off when you leave
  it. Calls and alarms still come through.
- **Tap zones you set up.** Back, Forward and Menu are small zones you can move and resize; a tap
  anywhere else does nothing. Or turn pages with the volume buttons.
- **Exit takes a hold.** Leaving the book means holding a button for a moment, long enough to
  notice you are about to.
- **Formats:** EPUB, FB2, MOBI and AZW3 without DRM, PDF, DjVu, DOCX, DOC, ODT, RTF, HTML,
  Markdown and TXT. PDF and DjVu are cropped to the text and tinted to the reading tone.
- **Paper, sepia and night tones,** built-in or your own fonts, an interface in 50 languages.

No accounts, ads or analytics. The app has no network permission, and books stay on the device.
More in the [privacy policy](PRIVACY.md).

## Install

Get it on [Google Play](https://play.google.com/store/apps/details?id=app.inkmode), or download
the APK from [Releases](../../releases) and open it on the phone. Android 10 or newer.

Inkmode asks for one permission, Do Not Disturb access, with an explanation and the system screen
to grant it. Without it you can still read; notifications just stay on.

## Build

Requirements: JDK 17, the Android SDK (compile SDK 36) and NDK 28.2.13676358 for the DjVu library.

```bash
cd android
./gradlew test
./gradlew :app:assembleRelease
```

The APK lands in `android/app/build/outputs/apk/release/`. Without a signing key it is signed
with your debug key. To sign with your own key, put a `keystore.properties` file in `android/`
with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

### Layout

| Module | What it does |
| --- | --- |
| `core-model` | The book model: blocks, chapters, positions. Pure Kotlin. |
| `core-formats` | Parsers from every format into the model. Pure Kotlin. |
| `core-layout` | Pagination and page drawing with Android's text engine. |
| `core-fixed` | PDF (MuPDF) and DjVu (DjVuLibre, built from source over JNI). |
| `core-mode` | Do Not Disturb: the rule, the session and its safety timer. |
| `data` | The library database (Room). |
| `app` | The screens (Jetpack Compose) and the reader. |

## Licence

Inkmode is free software under the [GNU Affero General Public License 3.0](LICENSE).
Copyright © 2026 Vlad Fediushin.

It is built on MuPDF (AGPL 3.0), DjVuLibre (GPL 2.0 or later), libjpeg from the Independent JPEG
Group, jsoup, juniversalchardet, AndroidX and Kotlin libraries, and the Literata and Source Sans 3
fonts (SIL OFL). Details are in [THIRD_PARTY.md](THIRD_PARTY.md).
