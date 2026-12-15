# TeleCloud (Native)

100% native Android app — **no WebView, no web dependency**. All data goes
**only to Telegram** (your own account) via TDLib.

## What it is

A Telegram-based cloud gallery: photos and videos are stored in your own
Telegram "Saved Messages" chat. Telegram's cloud is the only storage — there
is no other server anywhere in this app.

## Architecture

- **Language**: Kotlin, Jetpack (AppCompat, RecyclerView, ViewPager2)
- **Telegram**: TDLib (tdjni native library, 4 ABIs) — the same engine
  Telegram's official apps use
- **Images**: Glide for efficient cached rendering
- **UI**: native Views only — zero WebView usage

## Features (v2.0)

- Phone + code + cloud-password login
- Saved Messages gallery: 3-column Google-Photos-style grid, 2dp gap
- Thumbnail preview via TDLib thumbnail files (fast, low RAM)
- Full-screen viewer with swipe paging (ViewPager2)
- Photo/video upload via system picker, foreground-service progress
- Downloads & uploads only talk to Telegram servers

## Data flow guarantee

The ONLY network endpoints this app can reach are Telegram's own servers,
handled inside TDLib. No analytics, no update checker, no third-party SDK,
no WebView (verified: no web URLs exist in the built APK).

## Building

GitHub Actions builds signed APKs on every push to `main`. Keystore comes
from the `KEYSTORE_B64` repo secret (`telegramgallery` keystore, passwords
`telegramgallery`, alias `telegramgallery`).

Two ABI variants are produced:
- `TeleCloud-2.0-arm64-v8a-release.apk` — modern phones (64-bit)
- `TeleCloud-2.0-armeabi-v7a-release.apk` — older phones (32-bit)

## Layout

```
app/src/main/java/com/md/clouddrive/
  Td.kt              TDLib client wrapper (Telegram-only networking)
  LoginActivity.kt   phone -> code -> password login flow
  MainActivity.kt    folder list (Saved Messages)
  GalleryActivity.kt native photo grid
  ViewerActivity.kt  full-screen pager viewer
  UploadService.kt   foreground upload service
  GridSpacing.kt     2dp grid decoration
app/libs/tdlib-core.aar  precompiled TDLib (org.drinkless.tdlib)
```
