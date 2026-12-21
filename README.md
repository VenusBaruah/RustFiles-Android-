# Rustfiles

An ultra-fast, lightweight Android File Manager built with **Rust + Tauri v2** and a single-file vanilla HTML/CSS/JS frontend (~5.3 MB APK, zero Node.js/npm bloat).

## Downloads (Versioned APKs)

Grab the latest installable `arm64-v8a` APK from the **[Releases](https://github.com/VenusBaruah/RustFiles-Android-/releases)** page.

## Features

- **Native Rust Engine:** Fast directory listing, deep category storage breakdown (`statvfs`), recursive search, create folder/file, rename, copy, move, and collision-safe paste.
- **Universal File Opening:**
  - In-app **Photo Gallery** (lazy thumbnails, swipe left/right, pinch-to-zoom `1×–4×`, double-tap zoom)
  - In-app **Video Player** & **Audio Player**
  - In-app **Text / Code Preview**
  - Native Android **Open With** (`FileProvider` + `ACTION_VIEW`), **Share Sheet**, and **APK Installer**
- **Multi-Select Mode:** Long-press any item or tap **Select** to batch copy, move, or move to Recycle Bin.
- **Recycle Bin:** Safe trash in `.zomo_trash` with Restore, Delete Forever, and Empty Bin.
- **Sorting & Views:** Sort by Name, Date, Size, or Type (ascending/descending) + top-right **Grid / List** toggle.
- **Themes:** Instant Light / Dark Mode + independent **Frosted Glass** blur mode.
- **Settings:** Show Hidden Files, Show/Hide Recent Files on Home, and All Files Access shortcut.

## Local Build (`arm64-v8a` APK)

Prerequisites: Rust (`aarch64-linux-android` target), `tauri-cli` v2, OpenJDK 17, Android SDK & NDK.

```powershell
$env:ANDROID_HOME = "D:\Android\Sdk"
$env:NDK_HOME = "D:\Android\Sdk\ndk\26.3.11579264"
cargo tauri android build --apk --target aarch64
```

Output: `src-tauri/gen/android/app/build/outputs/apk/universal/release/app-universal-release.apk`

> **Note:** Local signing files (`*.jks`, `keystore.properties`) are intentionally excluded via `.gitignore`.

## Publishing a New APK Version

This repo includes a GitHub Actions workflow (`.github/workflows/release.yml`). To publish a new versioned APK release:

1. Bump the version in `src-tauri/Cargo.toml` and `src-tauri/tauri.conf.json`.
2. Commit and push a version tag:
   ```bash
   git tag v1.0.1
   git push origin v1.0.1
   ```
3. GitHub Actions automatically builds `Rustfiles-v1.0.1-arm64.apk` and attaches it to the new GitHub Release.
