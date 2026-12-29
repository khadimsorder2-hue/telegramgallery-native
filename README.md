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

## What's new in v34.6
- Enforced biometric App Lock (cold start + background return, glass unlock screen)
- Photo pinch-zoom / pan / double-tap in the viewer
- Video: ±10s skip, mute/unmute, playback speed (0.5x-2x)
- Selection action bar: select all / save / share / delete (with auto-download)
- Long-press context menu + file Details sheet (name, MIME, size, resolution, date)
- Folder search, pull-to-refresh, oldest-first sorting, premium empty state

## Features (v34.6)

- Phone + code + cloud-password login
- Saved Messages + cloud folders (private channels), category browser with
  Google-Photos-style grid, album stacks (tap to expand), selection mode
- Full-screen premium viewer: photos pinch-zoom, video Fit/Fill scale with
  live switching, full-screen mode, rotation (auto/landscape/portrait),
  landscape videos play Fill by default
- Dedicated premium icons for every file type (PDF, ZIP, APK, DOC, XLS,
  PPT, TXT, code, EXE, ISO, audio, video, images)
- Open With for every file (online or local): premium bottom sheet listing
  device apps that support the format (works on Android 11+ via `<queries>`)
- Light / Dark theme (first item in the + menu, instant-apply in Settings)
- Frosted-glass scrim behind the + speed dial (content blurs on API 31+)
- Folder sync to Telegram (SAF), background uploads, upload queue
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
