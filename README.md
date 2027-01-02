# TeleCloud (Native) — v37.8

100% native Android — Telegram TDLib only, no WebView. Your Telegram account becomes a personal cloud drive.

## What's new in v37.8

### Motion & polish
- MotionHelper — unified transition/motion engine across screens

### Changes
- Google Drive integration removed (back to pure Telegram cloud)

### Carried over (from 36.8 / 35.6)
- Repaired broken source drop: subfolder engine, proxy list API
  (AddedProxies), WifiShare helpers, split-APK installer compile fixes
- Video orientation locked to the video's own aspect ratio
- Telegram-style date-grouped gallery in every sort order
- Per-account cloud & sync folders
- A+/A− and Find in top ⋮ options menus
- All viewers follow the Home theme (light / dark / AMOLED)

## What's new in v36.8

### Cloud expansion
- Google Drive integration (setup wizard + native client)
- Cloud Bridge Hub — unified sync hub with foreground sync service
- Dual-Pane Transfer — side-by-side folder-to-folder moves
- Cloud Analytics — storage insights & usage breakdown
- Nested Virtual Subfolders inside private channels
- Split APK installer (install bundled splits in one tap)
- Home-screen folder shortcuts

### Carried over (from 35.6)
- Video orientation locked to the video's own aspect ratio — no free
  sensor rotation, no manual rotate button
- Telegram-style date-grouped gallery in every sort order
  (Settings › Gallery › "Show dates")
- Per-account cloud & sync folders — account switching shows only that
  account's folders
- A+/A− and Find in top ⋮ options menus (universal viewer + editor)
- All viewers follow the Home theme (light / dark / AMOLED)

## What's new in v35.6

### Video playback
- Orientation now follows the video's own aspect ratio: wide videos play in
  landscape, tall ones in portrait — locked. No free sensor rotation, no
  manual rotate button

### Gallery (Telegram-style)
- Same-date uploads group under one date header in every sort order —
  toggle it in Settings › Gallery › "Show dates"

### Accounts
- Cloud folders & auto-sync folders are now per-account: after switching
  accounts you only see the folders that account created or imported

### Viewers
- A+/A− text size and Find moved from the bottom bar into a top ⋮ options
  menu (universal viewer + text editor)
- Every viewer now follows the same theme as Home (light / dark / AMOLED)

## What's new in v35.5

### Discover & organize
- Unified Search — one search across cloud, local and metadata
- Tag Manager — tag files, filter by tags
- Dynamic Album Manager — build/rename/reorder albums on the fly
- Memories + Photo Places — time & location based resurfacing

### More power tools
- Cloud Notes — notes synced through Telegram Cloud
- Saved Links — collect & revisit links
- App Manager — inspect installed apps
- Screenshot Manager — dedicated screenshots hub
- Checksum Helper — MD5/SHA verification of files
- Stream URL Player — play direct URLs natively
- Offline Pin Manager — pin files for offline access

### Player & UI
- Mini audio bar with queue controls across the app
- Wi-Fi Share, Local Files and Viewer polish

## What's new in v35.1

### On-Device Studio (Premium suite)
- People & Faces — on-device ML face grouping & search
- Duplicate & Similar — photo duplicate detection with cleanup
- Blurry Cleaner — blurred/washed-out photo detection
- Photo Text OCR — extract text from images
- Private Vault — hidden, app-locked storage
- Smart Albums — auto-generated albums
- Private Notes, QR & Barcodes, Remote URL → Cloud
- Smart Cleaner, Anti-Ban Shield, Upload Queue, Local Trash
- Photo Places (map), Memories, Batch Photo Optimizer

### Local Files hub
- Native file manager with folder tabs, trash & storage analyzer
- In-app viewers: PDF, ZIP/RAR/7Z/TAR (password-protected ZIP too), Markdown, Excel, universal viewer
- Local media viewer + text editor + doc scanner
- Wi-Fi Share — transfer files between phone and PC over the local network

### Auto Sync (Sync Hub)
- Background folder sync (MediaStore + SAF observers) via WorkManager
- Per-folder setup, progress notifications, offline-safe queueing

### Gallery & AI
- AI Gallery with smart labels, calendar filter, fast scroller
- ExoPlayer video with gesture overlay, trimmer & collage tools
- Photo editor, compare, EXIF sheet

### Security & account
- App Lock via device KeyguardManager (PIN/pattern/biometric, no third-party lib)
- FLAG_SECURE incognito mode, login rate-limit guard
- Telegram QR login (ZXing)

### Delivery & playback
- Jetpack Media3/ExoPlayer playback engine
- Large-file splitter for uploads beyond Telegram limits
- Home-screen quick-actions widget
- App updater with in-app release checks

## Build
```bash
./gradlew assembleRelease
```
CI: push to `main` → GitHub Actions builds signed APKs (arm64-v8a, armeabi-v7a, universal) and publishes a release automatically.
