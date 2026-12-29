# TeleCloud (Native) — v35.1

100% native Android — Telegram TDLib only, no WebView. Your Telegram account becomes a personal cloud drive.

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
