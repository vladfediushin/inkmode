# Inkmode — logo and store images

The logo is an open book with a ribbon bookmark. The SVGs are the sources; the PNGs are rendered from them.

| File | What it is | Where it goes |
| --- | --- | --- |
| `inkmode-icon-512.png` | App icon, 512×512, full square (Play rounds the corners itself) | Play Console › Store listing › App icon |
| `inkmode-feature-graphic-1024x500.png` | Feature graphic, 1024×500 | Play Console › Store listing › Feature graphic |
| `inkmode-lockup.png` | Logo + wordmark, transparent background | site, About screen, press |
| `inkmode-mark-1024.png` | The mark alone for light backgrounds (ink book, orange ribbon), transparent | anywhere a light background needs the mark |
| `inkmode-mark-light-1024.png` | The mark alone for dark backgrounds (paper book, orange ribbon), transparent | anywhere a dark background needs the mark |

Google Play texts, screenshots and the order to upload them in are in `play/listing.md`.

The Android launcher icon is the same drawing as vector layers: `android/app/src/main/res/drawable/ic_launcher_foreground.xml` (plus `ic_launcher_monochrome.xml` and `mipmap-anydpi/ic_launcher.xml`).

## Colors

- Orange `#C2412D`: the icon background and the ribbon on light backgrounds
- Paper `#F3EFE6`: the book on orange or dark backgrounds
- Ink `#17171C`: the book on light backgrounds and the ribbon on orange

## Ribbon geometry

The ribbon's top edge is a piece of the right page's own top curve, and the page is cut where the ribbon lies, so no sliver of page shows above the ribbon. `ribbon_geometry.py` prints these paths; if the book or the ribbon moves, regenerate them rather than drawing the ribbon top by hand.

## Wordmark font

The wordmark is **Fraunces** (Google Fonts, SIL Open Font License), weight 500, optical size 48, with the **WONK axis at 0**. Fraunces's default "wonky" letters lean the n, m and h, so WONK 0 keeps them straight. The SVGs load the font from Google Fonts, so open them online, or install Fraunces before editing the text.

## Re-rendering the PNGs

Headless Chrome renders the SVGs at their own size, e.g.:

```bash
google-chrome --headless=new --hide-scrollbars --default-background-color=00000000 --virtual-time-budget=5000 --window-size=512,512 --screenshot="$PWD/inkmode-icon-512.png" "file://$PWD/inkmode-icon.svg"
```
