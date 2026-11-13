# Inkmode

**A book mode for your phone.** Inkmode is an Android e-book reader that turns the phone into a
single-purpose device while you read, the way an e-ink reader is one. Open a book and Do Not
Disturb comes on; leave the page and your phone is a phone again.

It is not a reader with a focus feature bolted on. It is a calm reader with as few features as
it can get away with, built for people who used to read and now open a book only to end up in a
messenger two pages later.

<p>
  <img src="docs/screenshots/library.png" width="240" alt="Library with the current book and a Continue button">
  <img src="docs/screenshots/page.png" width="240" alt="A page of a book: text only, no status bar">
  <img src="docs/screenshots/menu.png" width="240" alt="The reading menu over the page, with the tap zones and the hold-to-exit button">
</p>

<sub>The book in the screenshots is <i>El ingenioso hidalgo don Quijote de la Mancha</i> from the
<a href="https://www.cervantesvirtual.com/obra/el-ingenioso-hidalgo-don-quijote-de-la-mancha-2012/">Biblioteca Virtual Miguel de Cervantes</a>
(CC BY-NC 4.0), with the publisher's logo removed from the cover.</sub>

> Version 0.9, a public beta. It is in daily use, but expect rough edges.

## How it works

- **One tap in.** Tap *Continue* or a book: a second of fade, "Notifications are off until you
  stop reading", and the page.
- **Silence only while the page is on screen.** Notifications are muted through Android's own
  Do Not Disturb; calls always come through. Switch apps, lock the screen or close the book and
  Do Not Disturb turns off at once. Come back within a minute and you are straight back on the page.
- **A little friction on the way out.** Exit is a button you hold for a moment, not a tap. No
  "are you sure?", no guilt.
- **Nothing on the page but the page.** No status bar, clock or notifications; the battery shows
  up only when it is nearly flat. Pages turn with a short soft change, like e-ink, not a slide.
- **Small tap zones.** Two corners at the bottom turn pages, a small zone in the middle opens the
  menu, and a tap anywhere else does nothing. Volume buttons turn pages too. Zones can be moved
  and resized.

What it deliberately does not have: reminders, streaks, goals, badges, social features,
recommendations, a progress bar on the page, or a "shield" that blocks other apps.

## Features

- **Formats:** EPUB 2/3, FB2 and FB2.ZIP, MOBI/AZW/AZW3 (without DRM), TXT, HTML, DOCX, DOC, ODT,
  RTF, Markdown, PDF and DjVu. Any of them can come in a ZIP; TXT and FB2 encodings are detected.
- **PDF and DjVu** read like on e-readers: fit to width, the page shown screen by screen, margins
  cropped automatically or by hand, and the page tinted to the reading theme.
- **Typography:** Literata and Source Sans 3 built in, or your own TTF/OTF fonts; size, margins,
  line spacing, optional justification with hyphenation.
- **Three tones,** paper, sepia and night, none of them pure white, and brightness for the app's
  window only.
- **Navigation:** table of contents, bookmarks, full-text search, footnotes in a sheet.
- **Library:** add files, open them from other apps with *Open with* or *Share*, or connect a
  folder whose new books are picked up on their own.
- **Orientation** chosen in the menu, not by the phone's sensor, so reading lying down does not
  flip the text.
- **Interface in 50 languages,** including right-to-left ones.

## Privacy

Inkmode does not go online. There are no accounts, analytics or ads, and books stay on the
device. The app has no network permission at all.

Errors are written to a small local log with file paths and book names taken out. It leaves the
phone only if you share it yourself from Settings. The full [privacy policy](PRIVACY.md) is short.

## Install

Download the APK from [Releases](../../releases) and open it on the phone. Android 10 or newer.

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
